package uz.minipolya.minipolya_backend.service;

import lombok.RequiredArgsConstructor;
import org.mapstruct.factory.Mappers;
import uz.minipolya.minipolya_backend.mapper.StadiumMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.minipolya.minipolya_backend.config.AppProperties;
import uz.minipolya.minipolya_backend.audit.AuditAction;
import uz.minipolya.minipolya_backend.audit.AuditEntityType;
import uz.minipolya.minipolya_backend.audit.AuditEntry;
import uz.minipolya.minipolya_backend.audit.AuditLabels;
import uz.minipolya.minipolya_backend.dto.response.GameChallengeResponse;
import uz.minipolya.minipolya_backend.dto.response.GameTeamResponse;
import uz.minipolya.minipolya_backend.entity.Booking;
import uz.minipolya.minipolya_backend.entity.Game;
import uz.minipolya.minipolya_backend.telegram.BookingNotices;
import uz.minipolya.minipolya_backend.entity.GameMessage;
import uz.minipolya.minipolya_backend.entity.GameParticipant;
import uz.minipolya.minipolya_backend.entity.GameParticipant.Side;
import uz.minipolya.minipolya_backend.entity.GameTeam;
import uz.minipolya.minipolya_backend.entity.Payment;
import uz.minipolya.minipolya_backend.entity.SavedCard;
import uz.minipolya.minipolya_backend.entity.Stadium;
import uz.minipolya.minipolya_backend.entity.Team;
import uz.minipolya.minipolya_backend.entity.TeamLevel;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.exception.BadRequestException;
import uz.minipolya.minipolya_backend.exception.CardDeclinedException;
import uz.minipolya.minipolya_backend.exception.ConflictException;
import uz.minipolya.minipolya_backend.exception.ForbiddenException;
import uz.minipolya.minipolya_backend.exception.PaymentPendingException;
import uz.minipolya.minipolya_backend.exception.PaymentStepFailedException;
import uz.minipolya.minipolya_backend.exception.ProviderUnavailableException;
import uz.minipolya.minipolya_backend.exception.ResourceNotFoundException;
import uz.minipolya.minipolya_backend.exception.TeamAlreadyPlayingException;
import uz.minipolya.minipolya_backend.exception.SlotAlreadyBookedException;
import uz.minipolya.minipolya_backend.repository.BookingRepository;
import uz.minipolya.minipolya_backend.repository.GameParticipantRepository;
import uz.minipolya.minipolya_backend.repository.GameRepository;
import uz.minipolya.minipolya_backend.repository.GameTeamRepository;
import uz.minipolya.minipolya_backend.repository.TeamMemberRepository;
import uz.minipolya.minipolya_backend.repository.TeamRepository;
import uz.minipolya.minipolya_backend.util.CancellationPolicy;
import uz.minipolya.minipolya_backend.util.TeamGameSplit;
import uz.minipolya.minipolya_backend.util.TeamPaymentQuote;
import uz.minipolya.minipolya_backend.dto.response.TeamGameQuoteResponse;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The money side of a team-vs-team game, which does not look like any other
 * game flow and so lives apart from {@link GameService}.
 *
 * <p>A team game has three states. <b>WAITING</b> — one team in, looking for an
 * opponent; the slot is <em>not</em> booked and stays free for everyone, and
 * the waiting team's money is only on hold. <b>CONFIRMED</b> — two teams in and
 * a {@code source = game} booking exists. <b>CANCELLED</b>. A confirmed game
 * can fall back to WAITING when one team leaves, which is why a team's money
 * hangs off a {@link GameTeam} row rather than off the booking: the booking is
 * cancelled and later recreated, while the remaining team's payments stay put.
 *
 * <p>Each team pays the platform fee plus an owner advance in the app when it
 * joins, and settles its remainder later — see {@link TeamGameSplit} for the
 * arithmetic.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TeamGameService {

    /** Fixed copy: an opponent arriving inside the window could not get there in time. */
    static final String TOO_LATE_TO_JOIN =
            "O'yin boshlanishiga 3 soatdan kam qoldi, qo'shilib bo'lmaydi";

    /**
     * Creating a team game (or quoting one) once its opponent deadline has passed: no
     * opponent could join it any more, so the timeout job would end it within the minute
     * after holding the team's money for nothing.
     */
    public static final String TOO_LATE_TO_CREATE =
            "O'yin boshlanishiga 3 soatdan kam qoldi, raqib qidirib bo'lmaydi";

    /** Date filters are Tashkent days; games are stored in UTC. */
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    /**
     * Stand-in id for "no filter" / "no team". The query never receives a null
     * uuid, and no real row can carry this one.
     */
    private static final UUID NO_TEAM = new UUID(0L, 0L);

    /** How far ahead an unfiltered challenge search looks. */
    private static final int FAR_FUTURE_YEARS = 5;

    private static final String STATUS_WAITING = "open";
    private static final String STATUS_CONFIRMED = "confirmed";

    /** Stateless: a challenge card's location is built as the game detail's is. */
    private static final StadiumMapper STADIUM_MAPPER = Mappers.getMapper(StadiumMapper.class);

    private final GameRepository gameRepository;
    private final GameTeamRepository gameTeamRepository;
    private final GameParticipantRepository participantRepository;
    private final BookingRepository bookingRepository;
    private final PaymentService paymentService;
    private final SavedCardService savedCardService;
    private final PlatformSettingsService platformSettingsService;
    private final NotificationService notificationService;
    private final AuditService auditService;
    private final CancellationPolicy cancellationPolicy;
    private final AppProperties appProperties;
    private final TeamMemberRepository teamMemberRepository;
    private final TeamRepository teamRepository;
    /** Only to write the chat's system lines when a game is confirmed; never read from here. */
    private final GameMessageService gameMessageService;
    /** A join commits after every step (see {@link #join}); everything else here is ordinary {@code @Transactional}. */
    private final org.springframework.transaction.PlatformTransactionManager transactionManager;

    /**
     * Asks ATMOS about a joiner's charge that had no clear answer, while the leader waits —
     * the same as a booking does. Set by Spring, lazily: the settler reaches this service
     * through {@code PaymentReconcileService}, so it cannot be a constructor argument. Null in
     * unit tests that build this service by hand, which then leave the row to the job as before.
     */
    private PaymentSettler paymentSettler;

    @org.springframework.beans.factory.annotation.Autowired
    void setPaymentSettler(@org.springframework.context.annotation.Lazy PaymentSettler paymentSettler) {
        this.paymentSettler = paymentSettler;
    }

    /**
     * Puts the creating team on side A and holds its fee and advance. No
     * booking is written: a waiting game holds no slot.
     *
     * @throws BadRequestException when no card was given or the hold is declined —
     *                             either way the surrounding transaction rolls back
     *                             and no game survives
     */
    @Transactional
    public GameTeam createWaitingGame(Game game, Team teamA, User leader, UUID cardId) {
        return createWaitingGame(game, teamA, leader, cardId, null);
    }

    /**
     * As above, with the creating team's choice (T6): {@code MINIMUM} (also when absent) or
     * {@code FULL}; the chosen amount is HELD. A minimum the stadium cannot offer is full.
     */
    @Transactional
    public GameTeam createWaitingGame(Game game, Team teamA, User leader, UUID cardId,
                                      GameTeam.PaymentOption option) {
        if (cardId == null) {
            throw new BadRequestException("cardId is required to create a team game");
        }
        requireOpponentTimeLeft(game.getStartsAt(), OffsetDateTime.now(ZoneOffset.UTC));
        SavedCard card = savedCardService.requireOwnedCard(leader.getId(), cardId);
        // The caller (GameService.createGame) has the team's row locked.
        requireTeamFree(teamA, game.getStartsAt(), game.getEndsAt(), leader.getLanguage());
        int holdMinutes = holdMinutes(game, OffsetDateTime.now(ZoneOffset.UTC));

        GameTeam sideA = gameTeamRepository.saveAndFlush(
                teamEntry(game, teamA, leader, Side.A, option));

        Payment hold = paymentService.holdForTeamGame(sideA, card, holdMinutes);
        if (hold.getStatus() == Payment.Status.FAILED) {
            throw CardDeclinedException.of(hold, "Card payment was declined; the game was not created");
        }

        log.info("Team game created: gameId={} teamId={} option={} held={}",
                game.getId(), teamA.getId(), sideA.getPaymentOption(), sideA.getJoinPrice());
        return sideA;
    }

    /**
     * An opponent takes the free side of a waiting game. This is where the slot
     * is finally claimed, so the order is load-bearing:
     *
     * <ol>
     *   <li>record the joining team, so the partial unique index rejects a
     *       second opponent before anyone is charged;</li>
     *   <li>book the slot — if the overlap constraint rejects it, the slot has
     *       gone and the game is over: the waiting team gets everything back
     *       and the joining team is never charged;</li>
     *   <li>charge the joining team — if the card declines, the booking is
     *       removed again and the game goes on waiting;</li>
     *   <li>capture the waiting team's hold, last, because it is the only step
     *       that cannot be undone cheaply;</li>
     *   <li>confirm the booking and the game.</li>
     * </ol>
     */
    public GameTeam join(Game game, Team teamB, User leader, UUID cardId) {
        return join(game, teamB, leader, cardId, null);
    }

    /** As above, with the joining team's choice (T6): {@code MINIMUM} (also when absent) or {@code FULL}. */
    public GameTeam join(Game game, Team teamB, User leader, UUID cardId, GameTeam.PaymentOption option) {
        if (teamB == null) {
            throw new BadRequestException("teamId is required to join as team B");
        }
        if (cardId == null) {
            throw new BadRequestException("cardId is required to join a team game");
        }
        if (!teamB.getLeader().getId().equals(leader.getId())) {
            throw new ForbiddenException("Only the team leader can accept");
        }
        if (game.getTeamA() != null && game.getTeamA().getId().equals(teamB.getId())) {
            throw new BadRequestException("A team cannot play against itself");
        }
        if (OffsetDateTime.now(ZoneOffset.UTC).isAfter(opponentDeadline(game))) {
            throw new BadRequestException(TOO_LATE_TO_JOIN);
        }
        // Before step 0: no joining row, no booking, no payment row when card payments are off
        // or the owner cannot be paid. A join already under way (resumeJoin) is not stopped.
        savedCardService.requireNewCardPayment(game.getStadium(), leader.getLanguage());
        SavedCard card = savedCardService.requireOwnedCard(leader.getId(), cardId);

        // Step 0, committed before any money moves: the joining team (JOINING), the slot
        // (a pending booking) and the joiner's processing payment row.
        JoinStart start = step(() -> beginJoin(game.getId(), teamB, leader, option));

        // Steps 1-2: the joiner's charge — created (its ids committed), then confirmed.
        PaymentService.StepOutcome created = step(() -> paymentService.createCommittedCharge(start.paymentId(), card));
        if (created != PaymentService.StepOutcome.DONE) {
            step(() -> {
                abandonJoin(start.gameTeamId(), "The joining team's card was not charged");
                return null;
            });
            switch (created) {
                case UNAVAILABLE -> throw new ProviderUnavailableException(
                        "To'lov tizimi vaqtincha ishlamayapti. Birozdan so'ng qayta urinib ko'ring");
                case OWNER_NOT_CONNECTED -> throw new ProviderUnavailableException(PaymentService.OWNER_NOT_CONNECTED);
                case UNKNOWN -> throw new PaymentStepFailedException(CHARGE_UNCONFIRMED);
                default -> throw CardDeclinedException.of(
                        step(() -> paymentService.teamPaymentById(start.paymentId())), JOIN_DECLINED);
            }
        }
        Payment charge = step(() -> paymentService.confirmCommittedCharge(start.paymentId()));
        if (charge.getStatus() == Payment.Status.PROCESSING && paymentSettler != null) {
            // ATMOS answers pay/apply with "connection problem" (STPIMS-ERR-041) for money it
            // has taken: ask pay/get now rather than drop the join and refund it five minutes
            // later. Each attempt is its own transaction (this method holds none), and it is
            // the reconcile job's own call — a joining team's charge is only settled there,
            // never acted on: the join below still decides what the money was for.
            paymentSettler.settleNow(start.paymentId());
            charge = step(() -> paymentService.teamPaymentById(start.paymentId()));
        }
        if (charge.getStatus() != Payment.Status.PAID) {
            // Declined: nothing moved. Unanswered: the row stays processing and the
            // reconcile job gives the money back if it was taken — the team has left by then.
            step(() -> {
                abandonJoin(start.gameTeamId(), "The joining team's card was not charged");
                return null;
            });
            if (charge.getStatus() == Payment.Status.FAILED) {
                throw CardDeclinedException.of(charge, JOIN_DECLINED);
            }
            log.warn("Joining charge unanswered: gameId={} paymentId={}; the game goes on waiting",
                    game.getId(), charge.getId());
            throw new PaymentStepFailedException(CHARGE_UNCONFIRMED);
        }

        // Step 3 on: capture the waiting team's hold, then confirm — or undo everything.
        return switch (resumeJoin(start.gameTeamId())) {
            case CONFIRMED -> gameTeamRepository.findById(start.gameTeamId()).orElseThrow();
            case PENDING -> throw new PaymentPendingException(
                    "To'lov tasdiqlanmoqda. O'yin tasdiqlangani yoki bekor qilingani haqida xabar beramiz");
            default -> throw new PaymentStepFailedException(
                    "The other team's payment could not be taken, so the game is cancelled; "
                            + "your payment is being returned in full");
        };
    }

    static final String JOIN_DECLINED = "Card payment was declined; the game is still looking for an opponent";

    static final String CHARGE_UNCONFIRMED =
            "The card payment could not be confirmed; the game is still looking for an opponent. "
                    + "If the money was taken it will be returned in full";

    /** A team on (or joining) a live game: one at a time per hour. */
    private static final Set<GameTeam.Status> TEAM_IN_GAME = Set.of(GameTeam.Status.ACTIVE, GameTeam.Status.JOINING);

    /**
     * One team plays one game an hour. Call it holding the team's row lock
     * ({@code TeamRepository.findForUpdate}), so a parallel request waits and then sees this
     * one's game.
     *
     * @throws TeamAlreadyPlayingException 409 {@code TEAM_ALREADY_PLAYING}
     */
    private void requireTeamFree(Team team, OffsetDateTime startsAt, OffsetDateTime endsAt, String language) {
        if (gameTeamRepository.teamPlaysBetween(team.getId(), TEAM_IN_GAME, startsAt, endsAt)) {
            throw new TeamAlreadyPlayingException(language);
        }
    }

    /**
     * The team's row lock. Another request holding it past the lock timeout is putting this
     * team into a game right now: 409 {@code TEAM_ALREADY_PLAYING}, not a 500.
     */
    private Team lockTeam(UUID teamId, String language) {
        try {
            return teamRepository.findForUpdate(teamId)
                    .orElseThrow(() -> new ResourceNotFoundException("Team not found"));
        } catch (org.springframework.dao.PessimisticLockingFailureException ex) {
            log.info("Team {} busy: its row lock was not granted in time", teamId);
            throw new TeamAlreadyPlayingException(language);
        }
    }

    /** What step 0 recorded. */
    private record JoinStart(UUID gameTeamId, UUID paymentId) {
    }

    /** Where driving a join left it. */
    public enum JoinState {
        /** The hold was captured: the game is confirmed. */
        CONFIRMED,
        /** An answer is still unclear; the reconcile job carries on later. */
        PENDING,
        /** It could not go ahead: undone, everyone's money on its way back. */
        UNDONE
    }

    /** Step 0: everything a join needs on record before its first provider call. */
    private JoinStart beginJoin(UUID gameId, Team teamB, User leader, GameTeam.PaymentOption option) {
        Game game = gameRepository.findById(gameId)
                .orElseThrow(() -> new ResourceNotFoundException("Game not found"));
        if (!STATUS_WAITING.equals(game.getStatus())) {
            throw new BadRequestException("Game is not open for joining");
        }
        requireWaitingHoldsInPlace(game);
        // Not always side B. When the creating team walks out of a confirmed
        // game the team left behind is on side B, so the newcomer takes A.
        Side freeSide = freeSideOf(game);
        // Locked until this step commits, then checked: one game per team per hour.
        lockTeam(teamB.getId(), leader.getLanguage());
        requireTeamFree(teamB, game.getStartsAt(), game.getEndsAt(), leader.getLanguage());
        GameTeam joining;
        try {
            GameTeam entry = teamEntry(game, teamB, leader, freeSide, option);
            entry.setStatus(GameTeam.Status.JOINING);
            joining = gameTeamRepository.saveAndFlush(entry);
        } catch (DataIntegrityViolationException ex) {
            throw new BadRequestException("This game already has an opponent");
        }
        bookGameSlot(game);
        Payment row = paymentService.openJoinCharge(joining);
        log.info("Join started: gameId={} gameTeamId={} side={} paymentId={}",
                gameId, joining.getId(), freeSide.getValue(), row.getId());
        return new JoinStart(joining.getId(), row.getId());
    }

    /**
     * Carries a join on from wherever it stands — right after the joiner was charged, or,
     * from the reconcile job, after a crash or an unclear answer. Every step is committed
     * on its own and re-reads the rows, so running it twice, or after a crash, is safe:
     *
     * <ul>
     *   <li>the joiner's charge still unclear → wait (the job settles the row first);</li>
     *   <li>the joiner not charged → the join is dropped, the game goes on waiting;</li>
     *   <li>the game ended meanwhile → undo: the joiner gets everything back;</li>
     *   <li>otherwise capture the waiting team's hold: taken → the game is confirmed;
     *       refused with any code → undo everything; no clear answer → wait.</li>
     * </ul>
     */
    public JoinState resumeJoin(UUID gameTeamId) {
        Payment joinerCharge = step(() -> {
            GameTeam joining = gameTeamRepository.findById(gameTeamId).orElse(null);
            if (joining == null || joining.getStatus() != GameTeam.Status.JOINING) {
                return null;
            }
            return paymentService.teamPayments(gameTeamId).stream()
                    .filter(p -> p.getAmount() != null && p.getAmount() > 0)
                    .filter(p -> p.getPaymentType() == Payment.PaymentType.TEAM_GAME)
                    .findFirst().orElse(null);
        });
        GameTeam joining = gameTeamRepository.findById(gameTeamId).orElse(null);
        if (joining == null || joining.getStatus() != GameTeam.Status.JOINING) {
            return joining != null && joining.getStatus() == GameTeam.Status.ACTIVE ? JoinState.CONFIRMED : JoinState.UNDONE;
        }
        if (joinerCharge != null && joinerCharge.getStatus() == Payment.Status.PROCESSING) {
            return JoinState.PENDING;
        }
        if (joinerCharge == null || joinerCharge.getStatus() != Payment.Status.PAID) {
            step(() -> {
                abandonJoin(gameTeamId, "The joining team's card was not charged");
                return null;
            });
            return JoinState.UNDONE;
        }
        UUID gameId = joining.getGame().getId();
        if (!STATUS_WAITING.equals(step(() -> gameRepository.findById(gameId).orElseThrow().getStatus()))) {
            return undoJoin(gameTeamId, "The game ended while the team was joining");
        }

        // Step 3: the waiting team's holds, each marked capture_pending (committed), then captured.
        List<UUID> holds = step(() -> waitingHolds(gameId, gameTeamId));
        for (UUID holdId : holds) {
            step(() -> paymentService.markCapturePending(holdId));
            step(() -> paymentService.captureCommitted(holdId));
        }
        List<Payment> settled = step(() -> holds.stream()
                .map(id -> paymentService.teamPaymentById(id))
                .toList());
        if (settled.stream().anyMatch(p -> p.getStatus() == Payment.Status.CAPTURE_PENDING
                || p.getStatus() == Payment.Status.PROCESSING
                // F6: whether the hold was taken is an admin's to find out; the join waits for it.
                || p.getStatus() == Payment.Status.NEEDS_REVIEW)) {
            log.warn("Join of gameTeam {} waits: the waiting team's capture has no clear answer yet", gameTeamId);
            return JoinState.PENDING;
        }
        if (settled.stream().allMatch(p -> p.getStatus() == Payment.Status.CAPTURED)) {
            step(() -> {
                completeJoin(gameTeamId);
                return null;
            });
            return JoinState.CONFIRMED;
        }
        String why = settled.stream().map(Payment::getFailureReason).filter(java.util.Objects::nonNull)
                .findFirst().orElse("the hold is no longer there");
        return undoJoin(gameTeamId, "The other team's payment could not be taken: " + why);
    }

    /** The waiting team's payments a join has to capture: held, or already on their way. */
    private List<UUID> waitingHolds(UUID gameId, UUID joiningId) {
        List<UUID> ids = new java.util.ArrayList<>();
        for (GameTeam waiting : gameTeamRepository.findByGameIdAndStatus(gameId, GameTeam.Status.ACTIVE)) {
            if (waiting.getId().equals(joiningId)) {
                continue;
            }
            for (Payment p : paymentService.teamPayments(waiting.getId())) {
                if (p.getAmount() != null && p.getAmount() > 0 && p.getHoldExpiresAt() != null
                        && p.getStatus() != Payment.Status.FAILED) {
                    ids.add(p.getId());
                }
            }
        }
        return ids;
    }

    /** The hold was captured: the joining team is in, the booking and the game confirmed. */
    private void completeJoin(UUID gameTeamId) {
        GameTeam joining = gameTeamRepository.findForUpdate(gameTeamId).orElseThrow();
        if (joining.getStatus() != GameTeam.Status.JOINING) {
            return; // finished meanwhile
        }
        Game game = joining.getGame();
        Booking booking = bookingRepository.findByGameIdAndStatus(game.getId(), "pending").stream()
                .findFirst().orElseThrow(() -> new IllegalStateException("Join without its booking: " + gameTeamId));
        joining.setStatus(GameTeam.Status.ACTIVE);
        gameTeamRepository.save(joining);
        confirmBooking(game, booking);

        Team team = joining.getTeam();
        Side side = joining.getSide();
        if (side == Side.A) {
            game.setTeamA(team);
        } else {
            game.setTeamB(team);
        }
        String oldStatus = game.getStatus();
        game.setBookingId(booking.getId());
        game.setStatus(STATUS_CONFIRMED);
        gameRepository.save(game);

        User leader = joining.getLeader();
        if (participantRepository.findByGameIdAndUserId(game.getId(), leader.getId()).isEmpty()) {
            participantRepository.save(GameParticipant.builder()
                    .game(game).user(leader).side(side).status(GameParticipant.Status.JOINED).build());
        }
        // One message to each captain: the confirmation already names the team that joined.
        notifyConfirmed(game);
        // The chat opens with this confirmation, so it opens with the story of it.
        gameMessageService.systemMessage(game, GameMessage.EVENT_GAME_CONFIRMED, null);
        gameMessageService.systemMessage(game, GameMessage.EVENT_TEAM_JOINED, team.getName());
        auditService.record(AuditEntry.player(leader.getId(), AuditAction.GAME_JOINED)
                .entity(AuditEntityType.GAME, game.getId(), AuditLabels.game(game))
                .created("side", side)
                .created("team", team.getName()));
        auditService.record(AuditEntry.system(AuditAction.GAME_CONFIRMED)
                .entity(AuditEntityType.GAME, game.getId(), AuditLabels.game(game))
                .change("status", oldStatus, game.getStatus())
                .created("team" + side.getValue().toUpperCase(), team.getName())
                .created("bookingId", booking.getId())
                .reason("An opponent joined"));
        log.info("Team game confirmed: gameId={} joiningTeamId={} bookingId={}",
                game.getId(), team.getId(), booking.getId());
    }

    /**
     * A join dropped before its team paid anything: the team leaves, the pending booking
     * goes, the game goes on waiting. Nothing to give back.
     */
    private void abandonJoin(UUID gameTeamId, String reason) {
        GameTeam joining = gameTeamRepository.findForUpdate(gameTeamId).orElseThrow();
        if (joining.getStatus() != GameTeam.Status.JOINING) {
            return;
        }
        joining.setStatus(GameTeam.Status.CANCELLED);
        joining.setLeftAt(OffsetDateTime.now(ZoneOffset.UTC));
        gameTeamRepository.save(joining);
        bookingRepository.findByGameIdAndStatus(joining.getGame().getId(), "pending").forEach(bookingRepository::delete);
        log.info("Join dropped: gameTeamId={} reason={}", gameTeamId, reason);
    }

    /**
     * The join cannot go ahead after the joiner paid: everything is undone. First the
     * decision is committed — the game cancelled (if it was still waiting), every team out,
     * the slot freed, and each payment to give back marked {@code return_pending}; then the
     * money moves, each return in its own step. A crash in between leaves
     * {@code return_pending} rows the reconcile job completes the same way.
     */
    private JoinState undoJoin(UUID gameTeamId, String reason) {
        List<UUID> toReturn = step(() -> {
            GameTeam joining = gameTeamRepository.findForUpdate(gameTeamId).orElseThrow();
            if (joining.getStatus() != GameTeam.Status.JOINING) {
                return List.<UUID>of();
            }
            Game game = joining.getGame();
            List<UUID> ids = new java.util.ArrayList<>();
            List<GameTeam> teams = new java.util.ArrayList<>(List.of(joining));
            String oldStatus = game.getStatus();
            if (STATUS_WAITING.equals(oldStatus)) {
                // Nobody can play: the waiting team gets everything back too, as the rules say.
                game.setStatus("cancelled_slot_taken");
                gameRepository.save(game);
                teams.addAll(gameTeamRepository.findByGameIdAndStatus(game.getId(), GameTeam.Status.ACTIVE));
                auditService.record(AuditEntry.system(AuditAction.GAME_AUTO_CANCELLED)
                        .entity(AuditEntityType.GAME, game.getId(), AuditLabels.game(game))
                        .change("status", oldStatus, game.getStatus())
                        .reason(reason));
            }
            for (GameTeam team : teams) {
                for (Payment p : paymentService.teamPayments(team.getId())) {
                    if (paymentService.markReturnPending(p.getId())) {
                        ids.add(p.getId());
                    }
                }
                releaseTeam(team, OffsetDateTime.now(ZoneOffset.UTC));
            }
            bookingRepository.findByGameIdAndStatus(game.getId(), "pending").forEach(bookingRepository::delete);
            log.error("Join undone: gameId={} gameTeamId={} reason={}", game.getId(), gameTeamId, reason);
            return ids;
        });
        for (UUID paymentId : toReturn) {
            try {
                step(() -> {
                    paymentService.completeReturn(paymentId, reason);
                    return null;
                });
            } catch (RuntimeException ex) {
                // Left return_pending: the reconcile job finishes it.
                log.warn("Return of payment {} not finished now ({}); left for the reconcile job",
                        paymentId, ex.toString());
            }
        }
        if (!toReturn.isEmpty()) {
            Game game = gameTeamRepository.findById(gameTeamId).orElseThrow().getGame();
            notifyEnded(game, BookingNotices.Ended.CAPTURE_FAILED);
        }
        return JoinState.UNDONE;
    }

    /** R45: true while a team is half-way through joining this game (its payment being confirmed). */
    @Transactional(readOnly = true)
    public boolean joinPending(UUID gameId) {
        return gameTeamRepository.findByGameId(gameId).stream()
                .anyMatch(t -> t.getStatus() == GameTeam.Status.JOINING);
    }

    /** The game a team entry belongs to. */
    @Transactional(readOnly = true)
    public UUID gameIdOf(UUID gameTeamId) {
        return gameTeamRepository.findById(gameTeamId).orElseThrow().getGame().getId();
    }

    /** The joins left half-way for longer than a moment, for the reconcile job. */
    @Transactional(readOnly = true)
    public List<UUID> stuckJoins(OffsetDateTime startedBefore) {
        return gameTeamRepository.findByStatusAndJoinedAtBefore(GameTeam.Status.JOINING, startedBefore).stream()
                .map(GameTeam::getId)
                .toList();
    }

    /** Runs one step of a join in its own transaction, committed when it returns. */
    private <T> T step(java.util.function.Supplier<T> work) {
        return new org.springframework.transaction.support.TransactionTemplate(transactionManager)
                .execute(status -> work.get());
    }

    /**
     * A leader pulls their team out. What happens depends on how close to
     * kick-off it is, and the bands are checked in this order so they behave
     * sensibly even on a stadium whose cancellation window is shorter than the
     * opponent deadline:
     *
     * <ol>
     *   <li><b>Past the 3-hour point</b> — nobody could replace them in time,
     *       so the game is over. The team that stays gets everything back; the
     *       one that walked gets nothing. For a game still waiting there is no
     *       other team, and the timeout job would have refunded it anyway, so
     *       beating the job by hand must not cost it its money.</li>
     *   <li><b>Before the stadium's cancellation deadline</b> — everything
     *       back.</li>
     *   <li><b>After it</b> — nothing back.</li>
     * </ol>
     */
    @Transactional
    public void cancelByLeader(Game game, UUID userId) {
        GameTeam leaving = gameTeamRepository
                .findByGameIdAndLeaderIdAndStatus(game.getId(), userId, GameTeam.Status.ACTIVE)
                .orElseThrow(() -> new ForbiddenException("Only a team leader in this game can cancel it"));
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        boolean waiting = STATUS_WAITING.equals(game.getStatus());

        // Nothing is cancellable once kick-off has passed. The pitch was there
        // to be used, and cancelling would reverse a booking that may already
        // be completed and refund the opponent for a game they actually got.
        if (now.isAfter(game.getStartsAt())) {
            throw new BadRequestException("The game has already started and cannot be cancelled");
        }

        // A confirmed game holds a slot; freeing it is the first thing to do,
        // whichever band we are in.
        if (!waiting) {
            freeBooking(game, "A team cancelled and the game is looking for a new opponent");
        }

        if (now.isAfter(opponentDeadline(game))) {
            if (waiting) {
                // The timeout job would have refunded this team within the
                // minute; racing it by hand must not cost them their money.
                endWaitingGame(game, "cancelled_not_filled", "No opponent was found in time", userId,
                        BookingNotices.Ended.NOT_FILLED);
                return;
            }
            // Nobody can replace them in time, so the game is over: the leaver
            // forfeits and the team that stayed is made whole.
            paymentService.keepAllTeamPayments(leaving.getId());
            releaseTeam(leaving, now);
            endWaitingGame(game, "cancelled_not_filled",
                    "The opponent cancelled too close to kick-off", userId, BookingNotices.Ended.OPPONENT_LATE);
            UUID leaverId = leaving.getLeader().getId();
            safeNotify(() -> notificationService.teamGameYouLeft(leaverId, game, false));
            log.info("Confirmed team game ended: gameId={} leaverForfeited=true", game.getId());
            return;
        }

        boolean refundable = refundableNow(game, now);
        if (refundable) {
            paymentService.giveBackAllTeamPayments(leaving.getId(), "Team cancelled in time");
        } else {
            paymentService.keepAllTeamPayments(leaving.getId());
        }
        releaseTeam(leaving, now);

        if (waiting) {
            String oldStatus = game.getStatus();
            game.setStatus("cancelled_by_creator");
            gameRepository.save(game);
            UUID leaverId = leaving.getLeader().getId();
            safeNotify(() -> notificationService.teamGameYouLeft(leaverId, game, refundable));
            auditService.record(AuditEntry.player(userId, AuditAction.GAME_CANCELLED)
                    .entity(AuditEntityType.GAME, game.getId(), AuditLabels.game(game))
                    .change("status", oldStatus, game.getStatus())
                    .reason(refundOutcome(refundable)));
            log.info("Waiting team game cancelled by its leader: gameId={} refunded={}",
                    game.getId(), refundable);
            return;
        }
        reopenWithRemainingTeam(game, leaving, userId, refundable);
    }

    /**
     * The owner cancelled the booking, or an admin blocked the stadium. Neither
     * is any team's fault, so both get everything back whatever the window
     * says, and the game is over.
     */
    @Transactional
    public long cancelForBookingCancelled(UUID gameId, String reason) {
        Game game = gameRepository.findById(gameId)
                .orElseThrow(() -> new ResourceNotFoundException("Game not found"));
        if (isOver(game)) {
            return 0L; // already cancelled or played: nothing to give back twice
        }
        game.setBookingId(null);
        return endWaitingGame(game, "cancelled_slot_taken", reason, BookingNotices.Ended.PITCH_UNAVAILABLE);
    }

    /**
     * What a cancellation right now would actually return to this team — the
     * same bands {@link #cancelByLeader} applies, so the figure a leader is
     * shown is the figure they get.
     */
    @Transactional(readOnly = true)
    public long refundIfCancelledNow(Game game, GameTeam team, OffsetDateTime now) {
        if (now.isAfter(game.getStartsAt())) {
            return 0L; // nothing is cancellable any more, so nothing would come back
        }
        if (now.isAfter(opponentDeadline(game))) {
            // Past this point the canceller forfeits, unless it is the lone
            // waiting team, which the timeout job would refund anyway.
            boolean lone = STATUS_WAITING.equals(game.getStatus());
            return lone ? paymentService.refundableTeamTotal(team.getId()) : 0L;
        }
        return refundableNow(game, now) ? paymentService.refundableTeamTotal(team.getId()) : 0L;
    }

    /** The stadium's cancellation window, applied to a game rather than a booking. */
    private boolean refundableNow(Game game, OffsetDateTime now) {
        return cancellationPolicy.refundable(
                game.getStartsAt(), game.getStadium().getCancellationHours(), now);
    }

    /** Ends a game nobody can play and gives every team still in it everything back. SYSTEM. */
    @Transactional
    public long endWaitingGame(Game game, String cancelStatus, String reason) {
        BookingNotices.Ended why = "cancelled_slot_taken".equals(cancelStatus)
                ? BookingNotices.Ended.SLOT_TAKEN : BookingNotices.Ended.NOT_FILLED;
        return endWaitingGame(game, cancelStatus, reason, null, why);
    }

    /** As above, with the reason the captains are told ({@code why}). SYSTEM. */
    @Transactional
    public long endWaitingGame(Game game, String cancelStatus, String reason, BookingNotices.Ended why) {
        return endWaitingGame(game, cancelStatus, reason, null, why);
    }

    /**
     * As above, but ended by a leader's own cancellation when {@code cancelledBy} is set:
     * then it is that player's GAME_CANCELLED, not the system's GAME_AUTO_CANCELLED.
     */
    private long endWaitingGame(Game game, String cancelStatus, String reason, UUID cancelledBy,
                                BookingNotices.Ended why) {
        // The captains still in it, read before endGame takes their teams out.
        List<UUID> leaders = gameTeamRepository.findByGameIdAndStatus(game.getId(), GameTeam.Status.ACTIVE)
                .stream().map(entry -> entry.getLeader().getId()).toList();
        long given = endGame(game, cancelStatus, reason, cancelledBy);
        for (UUID leaderId : leaders) {
            // The captain who ended it by leaving hears that they left (everything comes back
            // here); every other captain hears why the game is off.
            safeNotify(() -> {
                if (leaderId.equals(cancelledBy)) {
                    notificationService.teamGameYouLeft(leaderId, game, true);
                } else {
                    notificationService.teamGameEnded(leaderId, game, why);
                }
            });
        }
        log.info("Team game ended: gameId={} status={} reason={} givenBack={}",
                game.getId(), cancelStatus, reason, given);
        return given;
    }

    /** A remainder payment on its way or arrived: no second one may start. */
    private static final Set<Payment.Status> REMAINDER_TAKEN_OR_TAKING = Set.of(
            Payment.Status.PROCESSING, Payment.Status.PAID, Payment.Status.CAPTURE_PENDING);

    /**
     * A leader settles their own team's remainder from a saved card. Allowed
     * before or after the game is played — paying late is still paying.
     *
     * @throws BadRequestException 400 "Already paid" when this team owes
     *                             nothing, whether because it already settled
     *                             or because its advance covered the pitch
     * @throws uz.minipolya.minipolya_backend.exception.BookingPaymentConflictException
     *         409 {@code PAYMENT_IN_PROGRESS} while a remainder payment of the team is
     *         processing, or has already arrived
     */
    @Transactional(noRollbackFor = uz.minipolya.minipolya_backend.exception.PaymentStepFailedException.class)
    public GameTeam payRemainder(UUID gameId, UUID userId, UUID cardId) {
        // Locked first, before anything loads the team: two taps run one after the other and
        // the second reads the first's committed rows (a lock on a copy already loaded would not).
        GameTeam team = gameTeamRepository
                .findForUpdateByGameIdAndLeaderIdAndStatus(gameId, userId, GameTeam.Status.ACTIVE)
                .orElseThrow(() -> new ForbiddenException("You do not lead a team in this game"));
        Game game = requireGame(gameId);
        requireOwing(team);
        boolean remainderTakenOrTaking = paymentService.teamPayments(team.getId()).stream()
                .filter(p -> p.getPaymentType() == Payment.PaymentType.REMAINDER)
                .filter(p -> p.getAmount() != null && p.getAmount() > 0)
                .anyMatch(p -> REMAINDER_TAKEN_OR_TAKING.contains(p.getStatus()));
        if (remainderTakenOrTaking) {
            throw new uz.minipolya.minipolya_backend.exception.BookingPaymentConflictException(
                    uz.minipolya.minipolya_backend.exception.BookingPaymentConflictException.IN_PROGRESS,
                    "A payment of this team's remainder is being processed");
        }

        savedCardService.requireNewCardPayment(game.getStadium(),
                team.getLeader() == null ? null : team.getLeader().getLanguage());
        SavedCard card = savedCardService.requireOwnedCard(userId, cardId);
        Payment payment = paymentService.chargeForTeamGame(team, card, Payment.PaymentType.REMAINDER);
        if (payment.getStatus() == Payment.Status.FAILED) {
            throw CardDeclinedException.of(payment, "Card payment was declined; the remainder is still owed");
        }
        if (payment.getStatus() == Payment.Status.PROCESSING) {
            // Kept (committed) for the reconcile job, which settles the remainder if it went through.
            throw new uz.minipolya.minipolya_backend.exception.PaymentStepFailedException(
                    "The card payment is still being confirmed; the remainder will be marked paid once it is");
        }

        GameTeam.RemainderStatus statusBefore = team.getRemainderStatus();
        Booking.RemainderMark markBefore = team.getRemainderMark();
        settleRemainder(game, team);
        String side = team.getSide().getValue().toUpperCase();
        auditService.record(AuditEntry.player(userId, AuditAction.GAME_REMAINDER_PAID)
                .entity(AuditEntityType.GAME, gameId, AuditLabels.game(game))
                .change("team" + side + ".remainderStatus", statusBefore, team.getRemainderStatus())
                .change("team" + side + ".remainderMark", markBefore, team.getRemainderMark())
                .created("team" + side + ".cardAmount", payment.getAmount()));
        log.info("Team remainder paid by card: gameId={} side={} amount={}",
                gameId, team.getSide().getValue(), payment.getAmount());
        return team;
    }

    /** T10: a cancelled game has nothing for the owner to collect or mark. */
    static final String GAME_CANCELLED = "This game is cancelled";
    /** T10: a waiting game holds no slot yet; its team's money is only on hold. */
    static final String GAME_NOT_CONFIRMED = "This game is not confirmed yet";
    /** T10: the team owes nothing (it paid in full, or settled the rest already). */
    static final String ALREADY_PAID = "Already paid";
    /** T10: no mark to undo. */
    static final String NO_MARK = "This team has no remainder mark";
    /** T10: the owner's same-day window has passed. */
    static final String ONLY_ADMIN_CAN_CHANGE = "Only an admin can change this mark";

    /**
     * The owner takes one team's remainder in cash ("Naqd olindi"): the same amount the team
     * would pay in the app, and the team gets the {@code cash_received} mark (T10, replacing a
     * {@code not_paid} one). The card and the cash race each other; whichever lands first
     * wins. 403 not the owner; 409 a cancelled or not yet confirmed game, nothing left to pay
     * ("Already paid"), or a card payment of the remainder still being confirmed.
     */
    @Transactional
    public GameTeam recordCashRemainder(UUID gameId, UUID ownerUserId, Side side) {
        Game game = requireGame(gameId);
        GameTeam team = requireMarkableByOwner(game, ownerUserId, side);
        boolean inFlight = paymentService.teamPayments(team.getId()).stream()
                .anyMatch(p -> p.getPaymentType() == Payment.PaymentType.REMAINDER
                        && (p.getStatus() == Payment.Status.PROCESSING || p.getStatus() == Payment.Status.CAPTURE_PENDING));
        if (inFlight) {
            throw new ConflictException("A payment for this team is being processed");
        }

        GameTeam.RemainderStatus statusBefore = team.getRemainderStatus();
        Booking.RemainderMark markBefore = team.getRemainderMark();
        // The same amount the team would pay in the app (what the cash row records).
        long cashAmount = cardPricing().teamRemainderPrice(team);
        paymentService.recordCashTeamRemainder(team, game.getStadium().getOwner());
        settleRemainder(game, team);
        team.markRemainder(Booking.RemainderMark.CASH_RECEIVED, ownerUserId, OffsetDateTime.now(ZoneOffset.UTC));
        gameTeamRepository.save(team);
        String prefix = "team" + side.getValue().toUpperCase();
        auditService.record(AuditEntry.owner(ownerUserId, AuditAction.CASH_RECEIVED)
                .entity(AuditEntityType.GAME, gameId, AuditLabels.game(game))
                .change(prefix + ".remainderStatus", statusBefore, team.getRemainderStatus())
                .change(prefix + ".remainderMark", markBefore, team.getRemainderMark())
                .created(prefix + ".cashAmount", cashAmount));
        log.info("Team remainder taken in cash: gameId={} side={} amount={}",
                gameId, side.getValue(), cashAmount);
        return team;
    }

    /**
     * T10: the owner says one team did not pay the rest ("Toʻlanmadi"). No charge, no penalty:
     * the remainder stands, the team can still pay it in the app (which clears the mark) and
     * the owner can still take cash (which replaces it). Same 403 / 409 as {@link #recordCashRemainder};
     * marking again changes nothing. Audited {@code REMAINDER_NOT_PAID}.
     */
    @Transactional
    public GameTeam markNotPaid(UUID gameId, UUID ownerUserId, Side side) {
        Game game = requireGame(gameId);
        GameTeam team = requireMarkableByOwner(game, ownerUserId, side);
        if (team.getRemainderMark() != Booking.RemainderMark.NOT_PAID) {
            Booking.RemainderMark before = team.getRemainderMark();
            team.markRemainder(Booking.RemainderMark.NOT_PAID, ownerUserId, OffsetDateTime.now(ZoneOffset.UTC));
            gameTeamRepository.save(team);
            String prefix = "team" + side.getValue().toUpperCase();
            auditService.record(AuditEntry.owner(ownerUserId, AuditAction.REMAINDER_NOT_PAID)
                    .entity(AuditEntityType.GAME, gameId, AuditLabels.game(game))
                    .change(prefix + ".remainderMark", before, team.getRemainderMark())
                    .created(prefix + ".remainingAmount", cardPricing().teamRemainderPrice(team)));
            log.info("Team remainder marked not paid: gameId={} side={}", gameId, side.getValue());
        }
        return team;
    }

    /**
     * T10: the owner undoes their mark on one team, until the end of the Tashkent day it was
     * set ({@link BookingService#markUndoableUntil}); later 409 "Only an admin can change this
     * mark". Undoing {@code cash_received} voids that cash row ({@code cancelled}) and puts the
     * remainder back as owed; undoing {@code not_paid} only clears it. 409 no mark.
     */
    @Transactional
    public GameTeam undoRemainderMarkByOwner(UUID gameId, UUID ownerUserId, Side side) {
        Game game = requireGame(gameId);
        if (game.getStadium().getOwner() == null || !game.getStadium().getOwner().getId().equals(ownerUserId)) {
            throw new ForbiddenException("You do not own this stadium");
        }
        GameTeam team = requireTeamOnSide(gameId, side);
        if (team.getRemainderMark() == null) {
            throw new ConflictException(NO_MARK);
        }
        if (!OffsetDateTime.now(ZoneOffset.UTC).isBefore(BookingService.markUndoableUntil(team.getRemainderMarkedAt()))) {
            throw new ConflictException(ONLY_ADMIN_CAN_CHANGE);
        }
        undoMark(game, team, AuditEntry.owner(ownerUserId, AuditAction.REMAINDER_MARK_UNDONE));
        return team;
    }

    /** T10: an admin undoes a team's remainder mark, at any time. Audited (ADMIN). */
    @Transactional
    public GameTeam undoRemainderMarkByAdmin(UUID gameId, UUID adminUserId, Side side) {
        Game game = requireGame(gameId);
        GameTeam team = requireTeamOnSide(gameId, side);
        if (team.getRemainderMark() == null) {
            throw new ConflictException(NO_MARK);
        }
        undoMark(game, team, AuditEntry.admin(adminUserId, AuditAction.REMAINDER_MARK_UNDONE));
        return team;
    }

    private void undoMark(Game game, GameTeam team, AuditEntry entry) {
        Booking.RemainderMark mark = team.getRemainderMark();
        GameTeam.RemainderStatus statusBefore = team.getRemainderStatus();
        Payment voided = null;
        if (mark == Booking.RemainderMark.CASH_RECEIVED) {
            voided = paymentService.voidLatestTeamCashPayment(team);
            if (voided != null) {
                // The cash no longer counts: the remainder is owed again.
                team.setRemainderStatus(GameTeam.RemainderStatus.UNPAID);
            }
        }
        team.clearRemainderMark();
        gameTeamRepository.save(team);
        if (game.getBookingId() != null) {
            bookingRepository.findById(game.getBookingId()).ifPresent(booking -> refreshBookingPayment(game, booking));
        }
        String prefix = "team" + team.getSide().getValue().toUpperCase();
        entry.entity(AuditEntityType.GAME, game.getId(), AuditLabels.game(game))
                .change(prefix + ".remainderMark", mark, null)
                .change(prefix + ".remainderStatus", statusBefore, team.getRemainderStatus());
        if (voided != null) {
            entry.change(prefix + ".cashPaymentStatus", Payment.Status.PAID, voided.getStatus());
        }
        auditService.record(entry);
        log.info("Team remainder mark undone: gameId={} side={} mark={} cashVoided={}",
                game.getId(), team.getSide().getValue(), mark.getValue(), voided != null);
    }

    /** The team on that side now (locked), or 404. */
    private GameTeam requireTeamOnSide(UUID gameId, Side side) {
        if (side == null) {
            throw new BadRequestException("side must be 'a' or 'b'");
        }
        GameTeam team = gameTeamRepository
                .findByGameIdAndSideAndStatus(gameId, side, GameTeam.Status.ACTIVE)
                .orElseThrow(() -> new ResourceNotFoundException("No team is on side " + side.getValue()));
        return gameTeamRepository.findForUpdate(team.getId()).orElse(team);
    }

    /**
     * The team whose remainder the owner may mark: 404 game; 403 "You do not own this
     * stadium"; 409 the game cancelled / not confirmed yet; 404 no team on that side; 409
     * "Already paid" when it owes nothing.
     */
    private GameTeam requireMarkableByOwner(Game game, UUID ownerUserId, Side side) {
        if (game.getStadium().getOwner() == null || !game.getStadium().getOwner().getId().equals(ownerUserId)) {
            throw new ForbiddenException("You do not own this stadium");
        }
        if (STATUS_WAITING.equals(game.getStatus())) {
            throw new ConflictException(GAME_NOT_CONFIRMED);
        }
        if (game.getStatus() != null && game.getStatus().startsWith("cancelled")) {
            throw new ConflictException(GAME_CANCELLED);
        }
        GameTeam team = requireTeamOnSide(game.getId(), side);
        if (!team.owesRemainder()) {
            throw new ConflictException(ALREADY_PAID);
        }
        return team;
    }

    /**
     * The challenge board. Only waiting team games before their 3-hour point —
     * a game nobody could reach in time is not an offer — and never one the
     * viewer's own team is already waiting on.
     *
     * @param date      a Tashkent calendar day, or null for any
     * @param format    the pitch format, or null for any
     * @param stadiumId one stadium, or null for any
     */
    @Transactional(readOnly = true)
    public Page<GameChallengeResponse> challenges(UUID userId, LocalDate date, String format,
                                                  UUID stadiumId, String level, Pageable pageable) {
        // An unknown level is a 400 before anything is queried, never "everything".
        TeamLevel teamLevel = TeamLevel.fromValue(level);
        // The window is always a real range, never a pair of nulls: the query
        // cannot take a null bind (see GameRepository.findChallenges). Its lower
        // bound never goes behind the 3-hour cutoff, so a stale date cannot
        // surface a game nobody could still join.
        OffsetDateTime cutoff = OffsetDateTime.now(ZoneOffset.UTC)
                .plusHours(appProperties.getGame().getOpponentDeadlineHours());
        OffsetDateTime from = cutoff;
        OffsetDateTime to = cutoff.plusYears(FAR_FUTURE_YEARS);
        if (date != null) {
            OffsetDateTime dayStart = date.atStartOfDay(TASHKENT).toOffsetDateTime();
            from = dayStart.isAfter(cutoff) ? dayStart : cutoff;
            to = date.plusDays(1).atStartOfDay(TASHKENT).toOffsetDateTime();
        }

        Page<Game> games = gameRepository
                .findChallenges(from, to,
                        stadiumId == null, stadiumId == null ? NO_TEAM : stadiumId,
                        format == null, format == null ? "" : format,
                        pageable, viewersTeamIds(userId), GameTeam.Status.ACTIVE,
                        // R45: not while another team is half-way through joining it.
                        GameTeam.Status.JOINING,
                        // Changeset 054: the waiting team's level, with a sentinel rather than
                        // a null bind when every level is wanted (see findChallenges).
                        teamLevel == null, teamLevel == null ? TeamLevel.HAVASKOR : teamLevel);
        // E9: every stadium's cover photo for the whole page, in one grouped query.
        Map<UUID, String> covers = coverPhotos(games.getContent().stream()
                .map(g -> g.getStadium().getId()).distinct().toList());
        return games.map(game -> {
            GameChallengeResponse card = toChallenge(game);
            String cover = covers.get(game.getStadium().getId());
            card.setStadiumPhotoUrl(cover);
            card.getLocation().setCoverPhotoUrl(cover);
            return card;
        });
    }

    /** The lowest-position photo of each stadium; a stadium with none is absent. */
    private Map<UUID, String> coverPhotos(List<UUID> stadiumIds) {
        Map<UUID, String> covers = new java.util.HashMap<>();
        if (stadiumIds.isEmpty()) {
            return covers;
        }
        List<Object[]> rows = gameRepository.findStadiumPhotoUrls(stadiumIds);
        if (rows != null) {
            for (Object[] row : rows) {
                covers.putIfAbsent((UUID) row[0], (String) row[1]);
            }
        }
        return covers;
    }

    /** The player price with the settings in force now; a quote never asks the payment service. */
    private CardPricing cardPricing() {
        return new CardPricing(platformSettingsService::current);
    }

    /** Money that arrived and was not given back. */
    private static final Set<Payment.Status> KEPT = Set.of(
            Payment.Status.PAID, Payment.Status.CAPTURED, Payment.Status.COMPLETED);

    /**
     * Each team's money as players see it: what the team pays on joining ({@code price}),
     * its remainder (the same in the app and in cash), what it paid in the app and what a
     * cancellation now would give back. No fee, advance or other breakdown.
     */
    @Transactional(readOnly = true)
    public List<GameTeamResponse> teamsOf(Game game) {
        return teamsOf(game, null);
    }

    /**
     * As above, for one viewer: the stadium's owner also gets {@code remainderMarkUndoableUntil}
     * (T9), the end of the Tashkent day their mark was set.
     */
    @Transactional(readOnly = true)
    public List<GameTeamResponse> teamsOf(Game game, UUID viewerId) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        CardPricing pricing = cardPricing().snapshot();
        boolean owner = viewerId != null && game.getStadium().getOwner() != null
                && viewerId.equals(game.getStadium().getOwner().getId());
        return gameTeamRepository.findByGameIdAndStatus(game.getId(), GameTeam.Status.ACTIVE).stream()
                .map(team -> {
                    List<Payment> payments = paymentService.teamPayments(team.getId());
                    long remainder = pricing.teamRemainderPrice(team);
                    return GameTeamResponse.builder()
                            .side(team.getSide())
                            .teamId(team.getTeam().getId())
                            .teamName(team.getTeam().getName())
                            .teamLevel(team.getTeam().getLevel())
                            .leaderId(team.getLeader().getId())
                            .leaderName(team.getLeader().getName())
                            .paymentOption(team.getPaymentOption() == null ? null : team.getPaymentOption().getValue())
                            // The breakdown, only for a team under the service-fee model: its half
                            // of the pitch, the fee F, and the two together. Older teams paid a
                            // grossed-up amount, so a breakdown would not add up; it is left out.
                            .pitchShare(team.getServiceFee() == null ? null
                                    : team.getJoinPrice() + team.getRemainderPrice() - team.getServiceFee())
                            .serviceFee(team.getServiceFee())
                            .totalAmount(team.getServiceFee() == null ? null
                                    : team.getJoinPrice() + team.getRemainderPrice())
                            .ofdUrl(latestOfdUrl(payments))
                            .price(pricing.teamJoinPrice(team))
                            .remainderAmount(remainder)
                            .remainderStatus(team.getRemainderStatus().getValue())
                            .paidAmount(paidAmount(payments))
                            .remainingAmount(team.owesRemainder() ? remainder : 0L)
                            .remainderMark(team.getRemainderMark() == null ? null : team.getRemainderMark().getValue())
                            .remainderMarkedAt(team.getRemainderMarkedAt())
                            .remainderMarkUndoableUntil(owner && team.getRemainderMark() != null
                                    ? BookingService.markUndoableUntil(team.getRemainderMarkedAt()) : null)
                            // What is on the card now: holds and settled charges not given back.
                            .paidInApp(paymentService.refundableTeamTotal(team.getId()))
                            .heldAmount(paymentService.heldTeamTotal(team.getId(), now))
                            .cancellationDeadline(cancellationPolicy.deadline(
                                    game.getStartsAt(), game.getStadium().getCancellationHours()))
                            .refundIfCancelledNow(refundIfCancelledNow(game, team, now))
                            .build();
                })
                .toList();
    }

    /** The fiscal receipt link ATMOS returned for the team's latest kept card payment, if any. */
    static String latestOfdUrl(List<Payment> payments) {
        return payments == null ? null : payments.stream()
                .filter(p -> p.getOfdUrl() != null && !p.getOfdUrl().isBlank())
                .filter(p -> HELD_OR_ARRIVED.contains(p.getStatus()))
                .max(java.util.Comparator.comparing(Payment::getCreatedAt,
                        java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder())))
                .map(Payment::getOfdUrl)
                .orElse(null);
    }

    /** Money held on the team's card or arrived (card and cash), not given back or voided. */
    private static final Set<Payment.Status> HELD_OR_ARRIVED = Set.of(
            Payment.Status.HELD, Payment.Status.CAPTURE_PENDING,
            Payment.Status.PAID, Payment.Status.CAPTURED, Payment.Status.COMPLETED);

    /** T9: what a team has paid for this game as players see it — held or arrived, card or cash. */
    static long paidAmount(List<Payment> payments) {
        return payments == null ? 0L : payments.stream()
                .filter(p -> p.getAmount() != null && p.getAmount() > 0)
                .filter(p -> HELD_OR_ARRIVED.contains(p.getStatus()))
                .mapToLong(Payment::getAmount)
                .sum();
    }

    /**
     * Each team's money for the admin panel: the players' view plus the platform fee, the
     * owner's advance and remainder in the owner's terms, what the owner receives of the
     * team's payments and what ATMOS takes of them.
     */
    @Transactional(readOnly = true)
    public List<GameTeamResponse> teamsForAdmin(Game game) {
        CardPricing pricing = cardPricing().snapshot();
        Map<Side, GameTeam> bySide = gameTeamRepository.findByGameIdAndStatus(game.getId(), GameTeam.Status.ACTIVE)
                .stream().collect(java.util.stream.Collectors.toMap(GameTeam::getSide, t -> t, (a, b) -> a));
        return teamsOf(game).stream().peek(response -> {
            GameTeam team = bySide.get(response.getSide());
            if (team == null) {
                return;
            }
            List<Payment> kept = paymentService.teamPayments(team.getId()).stream()
                    .filter(p -> KEPT.contains(p.getStatus()))
                    .filter(p -> p.getAmount() != null && p.getAmount() > 0)
                    .toList();
            response.setPlatformFee(team.getFeeAmount());
            // T9: the owner's net part of the team's joining payment (M − F, or its half of P).
            response.setOwnerPart(team.getAdvanceAmount());
            response.setOwnerAdvance(team.getAdvanceAmount());
            response.setOwnerRemainder(team.getRemainderAmount());
            response.setOwnerReceives(kept.stream()
                    .mapToLong(p -> p.getMethod() == Payment.Method.CASH
                            ? p.getAmount()
                            : pricing.ownerReceives(p.getOwnerAmount() == null ? 0L : p.getOwnerAmount()))
                    .sum());
            response.setAtmosFee(kept.stream()
                    .filter(p -> p.getMethod() != Payment.Method.CASH)
                    .mapToLong(pricing::atmosFee)
                    .sum());
        }).toList();
    }

    /**
     * What both teams of this game pay for it altogether, as players see it: each side's
     * joining price and remainder.
     */
    @Transactional(readOnly = true)
    public long playerTotal(Game game) {
        CardPricing pricing = cardPricing().snapshot();
        Map<Side, GameTeam> bySide = new java.util.EnumMap<>(Side.class);
        if (game.getId() != null) {
            for (GameTeam team : gameTeamRepository.findByGameIdAndStatus(game.getId(), GameTeam.Status.ACTIVE)) {
                bySide.putIfAbsent(team.getSide(), team);
            }
        }
        long total = 0;
        for (Side side : Side.values()) {
            GameTeam team = bySide.get(side);
            // A side that is in pays what it fixed on joining; a free side, in full, its whole half.
            total += team != null
                    ? pricing.teamJoinPrice(team) + pricing.teamRemainderPrice(team)
                    : quote(game, side, pricing).fullPrice();
        }
        return total;
    }

    /** The last moment a new opponent can still arrive in time to play. */
    public OffsetDateTime opponentDeadline(Game game) {
        return opponentDeadline(game.getStartsAt());
    }

    /** The opponent deadline of a team game that would start at {@code startsAt}. */
    public OffsetDateTime opponentDeadline(OffsetDateTime startsAt) {
        return startsAt.minusHours(appProperties.getGame().getOpponentDeadlineHours());
    }

    /**
     * Refuses a new team game at {@code startsAt} once its opponent deadline has passed
     * ({@link #TOO_LATE_TO_CREATE}), the same moment joining one is refused.
     */
    public void requireOpponentTimeLeft(OffsetDateTime startsAt, OffsetDateTime now) {
        if (now.isAfter(opponentDeadline(startsAt))) {
            throw new BadRequestException(TOO_LATE_TO_CREATE);
        }
    }

    /** Slack past the 3-hour point, so the timeout job can release the hold before it lapses. */
    static final int HOLD_SLACK_MINUTES = 120;

    /**
     * How long the creating team's hold must last: until the 3-hour point, when the game
     * either has an opponent (and the hold is captured) or is over (and it is released),
     * plus {@value #HOLD_SLACK_MINUTES} minutes of slack. Capped by
     * {@code ATMOS_HOLD_MAX_MINUTES} ({@code app.payments.hold-max-minutes}).
     *
     * <p>A game further off than the cap <b>cannot be created yet</b>, and that is the
     * deliberate choice between the two ways out. The alternative — create the game now and
     * place the hold later, once it is inside the window — would mean a game sitting on the
     * board with nobody's money behind it: a team could withdraw, or its card could be gone,
     * at the one moment an opponent has just committed. A team game's promise is that the
     * creating team's money is already held, so the hold is placed when the game is created
     * or the game is not created. The team is told how many days ahead it may create it and
     * comes back nearer the date; a game two weeks away wanted a 19 591-minute hold, which
     * is what this refuses.
     */
    int holdMinutes(Game game, OffsetDateTime now) {
        long minutes = Math.max(0, Duration.between(now, opponentDeadline(game)).toMinutes()) + HOLD_SLACK_MINUTES;
        int max = appProperties.getPayments().getHoldMaxMinutes();
        if (minutes > max) {
            throw new BadRequestException("A team game can be created at most " + holdHorizonDays()
                    + " days before kick-off: creating it holds your team's money on the card until"
                    + " the game is confirmed, and a card payment cannot hold it for longer."
                    + " Create the game nearer the date.");
        }
        return (int) minutes;
    }

    /**
     * How far ahead a team game can be created, in whole days: the hold cap, plus the hours
     * before kick-off the hold need not cover ({@code app.game.opponent-deadline-hours}),
     * less the slack it must ({@value #HOLD_SLACK_MINUTES} minutes). Whole days, rounded
     * down, because this is what a player is told and a day they are promised must work.
     */
    int holdHorizonDays() {
        long ahead = (long) appProperties.getPayments().getHoldMaxMinutes()
                + appProperties.getGame().getOpponentDeadlineHours() * 60L
                - HOLD_SLACK_MINUTES;
        return (int) Math.max(0, ahead / (24 * 60));
    }

    // ---- Helpers ----

    /**
     * Takes the slot with a pending {@code source = game} booking. A rejection
     * from the overlap constraint means somebody booked the pitch while the
     * game waited: the game is over and the waiting team gets everything back.
     */
    private Booking bookGameSlot(Game game) {
        Booking booking = Booking.builder()
                .stadium(game.getStadium())
                .user(game.getCreator())
                .source("game")
                .status("pending")
                .paymentStatus(Booking.PaymentStatus.UNPAID)
                .paidAmount(0L)
                .startsAt(game.getStartsAt())
                .endsAt(game.getEndsAt())
                .durationHours((int) Duration.between(game.getStartsAt(), game.getEndsAt()).toHours())
                .price(game.getTotalPrice())
                // The teams' debts live on game_teams; the booking keeps the owner's terms.
                .pricingModel(Booking.PricingModel.NET)
                .gameId(game.getId())
                .build();
        try {
            return bookingRepository.saveAndFlush(booking);
        } catch (DataIntegrityViolationException ex) {
            // Deliberately no compensation here. A failed flush poisons this
            // EntityManager, and anything we did next would roll back with the
            // throw below — while provider calls would NOT roll back, leaving
            // money moved with no record of it. Whoever took the slot cancels
            // this game and refunds its waiting team from their own committed
            // transaction (BookingService.createBooking and
            // TeamGameService.join both call cancelGamesOnSlot), and
            // GameTimeoutJob is the backstop.
            log.info("Game {} lost its slot to another booking while joining", game.getId());
            throw new SlotAlreadyBookedException("That time slot is already booked");
        }
    }

    /** A join must not go ahead while the waiting team's hold is still unconfirmed. */
    private void requireWaitingHoldsInPlace(Game game) {
        for (GameTeam waiting : gameTeamRepository.findByGameIdAndStatus(game.getId(), GameTeam.Status.ACTIVE)) {
            boolean unsettled = paymentService.teamPayments(waiting.getId()).stream()
                    .anyMatch(p -> p.getStatus() == Payment.Status.PROCESSING
                            || p.getStatus() == Payment.Status.NEEDS_REVIEW);
            if (unsettled) {
                throw new BadRequestException(
                        "The other team's payment is still being confirmed; try again in a few minutes");
            }
        }
    }

    /** Both advances are on the pitch now, so the booking is part-paid (or paid outright). */
    private void confirmBooking(Game game, Booking booking) {
        booking.setStatus("confirmed");
        booking.setExpiresAt(null);
        refreshBookingPayment(game, booking);
    }

    /**
     * Recomputes what the booking has received from the teams currently in the
     * game: their advances, plus any remainder already settled. The platform
     * fee is never part of it — it is not money for the pitch.
     */
    void refreshBookingPayment(Game game, Booking booking) {
        List<GameTeam> teams = gameTeamRepository.findByGameIdAndStatus(game.getId(), GameTeam.Status.ACTIVE);
        if (!teams.isEmpty() && teams.stream().allMatch(t -> t.getJoinPrice() != null)) {
            // T6: teams that chose minimum / full fixed their amounts in player terms, so the
            // booking counts in them too (player_price): what both teams pay altogether, and
            // what they paid of it — the remaining amount is then exactly their remainders.
            CardPricing pricing = cardPricing();
            long total = 0;
            long paid = 0;
            for (GameTeam team : teams) {
                long join = pricing.teamJoinPrice(team);
                long rest = pricing.teamRemainderPrice(team);
                total += join + rest;
                paid += join + (team.getRemainderStatus() == GameTeam.RemainderStatus.PAID ? rest : 0L);
            }
            booking.setPricingModel(Booking.PricingModel.PLAYER_PRICE);
            booking.setCardPrice(total);
            booking.setPaidAmount(paid);
            booking.setPaymentStatus(paid >= total ? Booking.PaymentStatus.PAID : Booking.PaymentStatus.PARTIALLY_PAID);
            bookingRepository.save(booking);
            return;
        }
        long paid = teams.stream()
                .mapToLong(GameTeam::paidTowardsPitch)
                .sum();
        booking.setPricingModel(Booking.PricingModel.NET);
        booking.setPaidAmount(paid);
        booking.setPaymentStatus(paid >= booking.getPrice()
                ? Booking.PaymentStatus.PAID
                : Booking.PaymentStatus.PARTIALLY_PAID);
        bookingRepository.save(booking);
    }

    /** Cancels the game and gives every team still in it everything back. */
    private long endGame(Game game, String status, String reason, UUID cancelledBy) {
        String oldStatus = game.getStatus();
        game.setStatus(status);
        gameRepository.save(game);
        long given = 0L;
        for (GameTeam entry : gameTeamRepository.findByGameIdAndStatus(game.getId(), GameTeam.Status.ACTIVE)) {
            given += paymentService.giveBackAllTeamPayments(entry.getId(), reason);
            releaseTeam(entry, OffsetDateTime.now(ZoneOffset.UTC));
        }
        AuditEntry audit = cancelledBy == null
                ? AuditEntry.system(AuditAction.GAME_AUTO_CANCELLED)
                : AuditEntry.player(cancelledBy, AuditAction.GAME_CANCELLED);
        auditService.record(audit
                .entity(AuditEntityType.GAME, game.getId(), AuditLabels.game(game))
                .change("status", oldStatus, game.getStatus())
                .reason(reason));
        return given;
    }

    /**
     * Gives the slot back. {@code cancelled_opponent_left} rather than one of
     * the ordinary cancel statuses, so the owner's schedule says why the pitch
     * is free again instead of blaming a player or the owner.
     */
    private void freeBooking(Game game, String reason) {
        if (game.getBookingId() == null) {
            return;
        }
        bookingRepository.findById(game.getBookingId()).ifPresent(booking -> {
            booking.setStatus("cancelled_opponent_left");
            booking.setCancelledAt(OffsetDateTime.now(ZoneOffset.UTC));
            booking.setCancellationReason(reason);
            bookingRepository.save(booking);
            notifyOwner(game);
        });
        game.setBookingId(null);
    }

    /**
     * One team is gone but the other is still in and there is still time to
     * find a replacement, so the game goes back to WAITING rather than ending.
     */
    private void reopenWithRemainingTeam(Game game, GameTeam leaving, UUID userId, boolean refunded) {
        String oldStatus = game.getStatus();
        String side = leaving.getSide().getValue().toUpperCase();
        String leavingTeam = leaving.getSide() == Side.A
                ? (game.getTeamA() == null ? null : game.getTeamA().getName())
                : (game.getTeamB() == null ? null : game.getTeamB().getName());
        if (leaving.getSide() == Side.A) {
            game.setTeamA(null);
        } else {
            game.setTeamB(null);
        }
        game.setStatus(STATUS_WAITING);
        gameRepository.save(game);

        for (GameTeam staying : gameTeamRepository.findByGameIdAndStatus(game.getId(), GameTeam.Status.ACTIVE)) {
            UUID leaderId = staying.getLeader().getId();
            safeNotify(() -> notificationService.teamGameOpponentLeft(leaderId, game));
        }
        UUID leaverId = leaving.getLeader().getId();
        safeNotify(() -> notificationService.teamGameYouLeft(leaverId, game, refunded));

        auditService.record(AuditEntry.player(userId, AuditAction.GAME_OPPONENT_LEFT)
                .entity(AuditEntityType.GAME, game.getId(), AuditLabels.game(game))
                .change("status", oldStatus, game.getStatus())
                .change("team" + side, leavingTeam, null)
                .reason(refundOutcome(refunded)));
        log.info("Team game reopened after a team left: gameId={} side={} refunded={}",
                game.getId(), leaving.getSide().getValue(), refunded);
    }

    private static String refundOutcome(boolean refunded) {
        return refunded ? "Cancelled in time: everything back" : "Cancelled after the deadline: nothing back";
    }

    private void notifyOwner(Game game) {
        if (game.getStadium().getOwner() == null) {
            return;
        }
        UUID ownerId = game.getStadium().getOwner().getId();
        safeNotify(() -> notificationService.teamGameSlotFreed(ownerId, game));
    }

    /** True once a game can no longer move: played, or already cancelled. */
    private boolean isOver(Game game) {
        return !STATUS_WAITING.equals(game.getStatus()) && !STATUS_CONFIRMED.equals(game.getStatus());
    }

    /**
     * A team that owes nothing cannot pay — whether because it already settled
     * or because its advance covered the whole pitch. Both answer the same way,
     * which is also what the owner's cash call gets once the card has landed.
     */
    private void requireOwing(GameTeam team) {
        if (!team.owesRemainder()) {
            throw new BadRequestException("Already paid");
        }
    }

    /**
     * A remainder paid by card whose answer came in late (the reconcile job): the team is
     * settled exactly as if the answer had arrived at once.
     */
    @Transactional
    public void settleRemainderPaidLate(GameTeam team) {
        if (team.getRemainderStatus() == GameTeam.RemainderStatus.PAID) {
            return;
        }
        settleRemainder(team.getGame(), team);
        log.info("Team remainder settled after a late answer: gameTeamId={}", team.getId());
    }

    /** Marks this team settled and brings the booking's paid amount up to date. */
    private void settleRemainder(Game game, GameTeam team) {
        team.setRemainderStatus(GameTeam.RemainderStatus.PAID);
        if (team.getRemainderMark() == Booking.RemainderMark.NOT_PAID) {
            // T10: paying the rest clears the owner's "not paid" (cash then sets its own mark).
            team.clearRemainderMark();
        }
        gameTeamRepository.save(team);
        if (game.getBookingId() != null) {
            bookingRepository.findById(game.getBookingId())
                    .ifPresent(booking -> refreshBookingPayment(game, booking));
        }
    }

    private Game requireGame(UUID gameId) {
        return gameRepository.findById(gameId)
                .orElseThrow(() -> new ResourceNotFoundException("Game not found"));
    }

    /**
     * Takes a team out of the game. Its {@code game_teams} row is kept, so its
     * payments stay explainable, and its players are taken out with it — a
     * leader whose team walked out must not keep reading the chat of the teams
     * still playing. Invited members carry no side and are left alone.
     */
    private void releaseTeam(GameTeam entry, OffsetDateTime now) {
        entry.setStatus(GameTeam.Status.CANCELLED);
        entry.setLeftAt(now);
        gameTeamRepository.save(entry);

        for (GameParticipant participant : participantRepository.findByGameId(entry.getGame().getId())) {
            if (participant.getSide() == entry.getSide()) {
                participant.setStatus(GameParticipant.Status.CANCELLED);
                participantRepository.save(participant);
            }
        }
    }

    /** Every captain the game ever had hears why it is off (a team just undone included). */
    private void notifyEnded(Game game, BookingNotices.Ended why) {
        for (GameTeam entry : gameTeamRepository.findByGameId(game.getId())) {
            if (entry.getLeader() == null) {
                continue;
            }
            UUID leaderId = entry.getLeader().getId();
            safeNotify(() -> notificationService.teamGameEnded(leaderId, game, why));
        }
    }

    /** Each captain: "Oʻyin tasdiqlandi!", with the other team's name and what their own team owes. */
    private void notifyConfirmed(Game game) {
        List<GameTeam> active = gameTeamRepository.findByGameIdAndStatus(game.getId(), GameTeam.Status.ACTIVE);
        for (GameTeam entry : active) {
            String opponent = active.stream()
                    .filter(other -> other != entry && other.getTeam() != null)
                    .map(other -> other.getTeam().getName())
                    .findFirst().orElse(null);
            UUID leaderId = entry.getLeader().getId();
            safeNotify(() -> notificationService.teamGameConfirmed(leaderId, game, entry, opponent));
        }
    }

    /** Notifications are best-effort — a failure must never undo a payment. */
    private void safeNotify(Runnable action) {
        try {
            action.run();
        } catch (Exception ex) {
            log.warn("Notification failed: {}", ex.toString());
        }
    }

    /**
     * Every team the viewer belongs to or leads, so their own waiting games are
     * not offered back to them. Padded with a sentinel because an empty
     * {@code IN (...)} is not valid SQL.
     */
    private List<UUID> viewersTeamIds(UUID userId) {
        Set<UUID> ids = new LinkedHashSet<>();
        ids.add(NO_TEAM);
        teamMemberRepository.findByUserId(userId).forEach(m -> ids.add(m.getTeam().getId()));
        teamRepository.findByLeaderId(userId).forEach(team -> ids.add(team.getId()));
        return List.copyOf(ids);
    }

    private GameChallengeResponse toChallenge(Game game) {
        GameTeam waiting = gameTeamRepository
                .findByGameIdAndSideAndStatus(game.getId(), Side.A, GameTeam.Status.ACTIVE)
                .or(() -> gameTeamRepository
                        .findByGameIdAndSideAndStatus(game.getId(), Side.B, GameTeam.Status.ACTIVE))
                .orElse(null);
        // The joining team takes whichever side is free, and the split gives
        // each side its own half, so quote the free one.
        Side freeSide = waiting != null && waiting.getSide() == Side.A ? Side.B : Side.A;
        // T8: what the free side pays now at the least (the minimum, or full when that is all
        // there is), what is left after it, and the full amount.
        TeamPaymentQuote quote = quote(game, freeSide, cardPricing());
        Stadium stadium = game.getStadium();

        return GameChallengeResponse.builder()
                .gameId(game.getId())
                .title(game.getTitle())
                .waitingTeamId(waiting == null ? null : waiting.getTeam().getId())
                .waitingTeamName(waiting == null ? null : waiting.getTeam().getName())
                .waitingTeamLevel(waiting == null ? null : waiting.getTeam().getLevel())
                .stadiumId(stadium.getId())
                .stadiumName(stadium.getName())
                .stadiumAddress(stadium.getAddress())
                .stadiumDistrict(stadium.getDistrict())
                .format(stadium.getFormat())
                .location(STADIUM_MAPPER.toLocationResponse(stadium))
                .startsAt(game.getStartsAt())
                .endsAt(game.getEndsAt())
                .durationHours((int) Duration.between(game.getStartsAt(), game.getEndsAt()).toHours())
                .totalPrice(playerTotal(game))
                .amountToPayNow(quote.minimumPrice())
                .remainderAmount(quote.minimumRemainder())
                .fullAmount(quote.fullPrice())
                .build();
    }

    /** What one side of this game may pay, with these settings (T4). */
    private static TeamPaymentQuote quote(Game game, Side side, CardPricing pricing) {
        return pricing.teamQuote(game.getTotalPrice(), game.getStadium().getMinBookingAmount(), side);
    }

    /**
     * T7: the options a team has for one side of a game of this price at this stadium —
     * player amounts only: minimum (when offered) with what is left after it, and full.
     */
    public TeamGameQuoteResponse quoteResponse(long price, Stadium stadium, Side side, OffsetDateTime startsAt) {
        TeamPaymentQuote quote = cardPricing().teamQuote(price, stadium.getMinBookingAmount(), side);
        List<TeamGameQuoteResponse.Option> options = new java.util.ArrayList<>();
        if (quote.minimumOffered()) {
            options.add(new TeamGameQuoteResponse.Option(GameTeam.PaymentOption.MINIMUM.getValue(),
                    quote.minimumPrice(), quote.minimumRemainder()));
        }
        options.add(new TeamGameQuoteResponse.Option(GameTeam.PaymentOption.FULL.getValue(), quote.fullPrice(), 0L));
        return TeamGameQuoteResponse.builder()
                .options(options)
                .pitchShare(quote.pitchShare())
                .serviceFee(quote.fee())
                .totalAmount(quote.fullPrice())
                .minimumUnavailableReason(quote.minimumUnavailableReason())
                .cancellationDeadline(cancellationPolicy.deadline(startsAt, stadium.getCancellationHours()))
                .build();
    }

    /**
     * T7: {@code GET /api/games/{id}/join-quote} — the options of the free side of a waiting
     * team game. 404 unknown; 400 not a team game, or no longer open for joining.
     */
    @Transactional(readOnly = true)
    public TeamGameQuoteResponse joinQuote(UUID gameId) {
        Game game = requireGame(gameId);
        if (!"team_vs_team".equals(game.getType())) {
            throw new BadRequestException("Only a team game has a join quote");
        }
        if (!STATUS_WAITING.equals(game.getStatus())) {
            throw new BadRequestException("Game is not open for joining");
        }
        if (OffsetDateTime.now(ZoneOffset.UTC).isAfter(opponentDeadline(game))) {
            throw new BadRequestException(TOO_LATE_TO_JOIN);
        }
        return quoteResponse(game.getTotalPrice(), game.getStadium(), freeSideOf(game), game.getStartsAt());
    }

    /**
     * The side a newcomer takes: whichever has no live occupant. A game with
     * both sides taken is not looking for anyone.
     */
    /** The side a joining team gets: whichever is free (B, unless the creating team left a confirmed game). */
    Side freeSide(Game game) {
        return freeSideOf(game);
    }

    private Side freeSideOf(Game game) {
        // A team still joining holds its side as firmly as one that is in.
        Set<Side> taken = gameTeamRepository.findByGameId(game.getId()).stream()
                .filter(t -> t.getStatus() != GameTeam.Status.CANCELLED)
                .map(GameTeam::getSide)
                .collect(java.util.stream.Collectors.toSet());
        if (!taken.contains(Side.A)) {
            return Side.A;
        }
        if (!taken.contains(Side.B)) {
            return Side.B;
        }
        throw new BadRequestException("This game already has an opponent");
    }

    /**
     * A new team entry with its payment fixed (T4/T6): the option (a minimum the stadium cannot
     * offer becomes full), the fee, the owner's advance and remainder in the owner's terms,
     * and the player amounts — what is held or charged now and what is left.
     */
    private GameTeam teamEntry(Game game, Team team, User leader, Side side, GameTeam.PaymentOption requested) {
        TeamPaymentQuote.Choice choice = quote(game, side, cardPricing()).choose(requested);
        return GameTeam.builder()
                .game(game)
                .team(team)
                .leader(leader)
                .side(side)
                .status(GameTeam.Status.ACTIVE)
                .paymentOption(choice.option())
                .feeAmount(choice.fee())
                .advanceAmount(choice.ownerAdvance())
                .remainderAmount(choice.ownerRemainder())
                .joinPrice(choice.joinPrice())
                .remainderPrice(choice.remainderPrice())
                // The service-fee model's marker: F frozen as charged, no gross-up, no rounding.
                .serviceFee(choice.fee())
                .remainderStatus(GameTeam.RemainderStatus.UNPAID)
                .build();
    }
}
