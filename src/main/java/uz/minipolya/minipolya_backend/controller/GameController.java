package uz.minipolya.minipolya_backend.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.minipolya.minipolya_backend.dto.request.CreateGameRequest;
import uz.minipolya.minipolya_backend.dto.request.GameCashRequest;
import uz.minipolya.minipolya_backend.dto.request.JoinGameRequest;
import uz.minipolya.minipolya_backend.dto.request.PayGameRemainderRequest;
import uz.minipolya.minipolya_backend.dto.response.ApiResponse;
import uz.minipolya.minipolya_backend.dto.response.GameChallengeResponse;
import uz.minipolya.minipolya_backend.dto.response.GameDetailResponse;
import uz.minipolya.minipolya_backend.dto.response.GameParticipantResponse;
import uz.minipolya.minipolya_backend.dto.response.GameResponse;
import uz.minipolya.minipolya_backend.dto.response.PageResponse;
import uz.minipolya.minipolya_backend.dto.response.PaymentInitResponse;
import uz.minipolya.minipolya_backend.exception.BadRequestException;
import uz.minipolya.minipolya_backend.service.PhoneGate;
import uz.minipolya.minipolya_backend.service.GameService;
import uz.minipolya.minipolya_backend.util.Pagination;

import java.time.LocalDate;
import java.util.UUID;
import java.util.function.Function;

@RestController
@RequiredArgsConstructor
public class GameController {

    private final GameService gameService;
    private final PhoneGate phoneGate;

    @PostMapping("/api/games")
    public ApiResponse<GameDetailResponse> create(@AuthenticationPrincipal UUID userId,
                                                  @Valid @RequestBody CreateGameRequest request) {
        phoneGate.require(userId);
        return ApiResponse.ok(gameService.createGame(request, userId), "Game created");
    }

    @GetMapping("/api/games/{id}")
    public ApiResponse<GameDetailResponse> detail(@AuthenticationPrincipal UUID userId,
                                                  @PathVariable UUID id) {
        return ApiResponse.ok(gameService.getGameDetail(id, userId));
    }

    @GetMapping("/api/games/open")
    public ApiResponse<PageResponse<GameResponse>> openGames(@RequestParam(required = false) UUID stadiumId,
                                                             @RequestParam(defaultValue = "0") int page,
                                                             @RequestParam(defaultValue = "20") int size) {
        PageRequest pageable = Pagination.of(page, size, Sort.by(Sort.Direction.ASC, "startsAt"));
        return ApiResponse.ok(PageResponse.from(gameService.getOpenGames(stadiumId, pageable), Function.identity()));
    }

    /**
     * Open challenges: waiting team-vs-team games an opponent could still join.
     * Casual games are not challenges and are never listed here.
     *
     * <p>{@code level} narrows the board to the waiting teams of that level
     * ({@code havaskor} / {@code orta} / {@code professional}); anything else is a 400, and
     * leaving it out lists every level, teams without one included.
     */
    @GetMapping("/api/games/challenges")
    public ApiResponse<PageResponse<GameChallengeResponse>> challenges(
            @AuthenticationPrincipal UUID userId,
            @RequestParam(required = false) LocalDate date,
            @RequestParam(required = false) String format,
            @RequestParam(required = false) UUID stadiumId,
            @RequestParam(required = false) String level,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageRequest pageable = Pagination.of(page, size, Sort.by(Sort.Direction.ASC, "startsAt"));
        return ApiResponse.ok(PageResponse.from(
                gameService.getChallenges(userId, date, format, stadiumId, level, pageable),
                Function.identity()));
    }

    /** {@code when=upcoming} (soonest first) or {@code past} (newest first); absent = all, latest first. */
    @GetMapping("/api/games/my")
    public ApiResponse<PageResponse<GameResponse>> myGames(@AuthenticationPrincipal UUID userId,
                                                           @RequestParam(required = false) String when,
                                                           @RequestParam(defaultValue = "0") int page,
                                                           @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(PageResponse.from(gameService.getMyGames(userId, when, page, size),
                Function.identity()));
    }

    @PostMapping("/api/games/{id}/join")
    public ApiResponse<GameParticipantResponse> join(@AuthenticationPrincipal UUID userId,
                                                     @PathVariable UUID id,
                                                     @Valid @RequestBody(required = false) JoinGameRequest request) {
        phoneGate.require(userId);
        String side = request == null ? null : request.getSide();
        UUID teamId = request == null ? null : request.getTeamId();
        UUID cardId = request == null ? null : request.getCardId();
        var option = request == null ? null : request.getPaymentOption();
        return ApiResponse.ok(gameService.joinGame(id, userId, side, teamId, cardId, option), "Joined game");
    }

    /**
     * T7: what a team creating a team game at this hour may pay — public like the rest of
     * {@code GET /api/stadiums/**}. 400 for an hour that cannot be booked, 404 unknown stadium.
     */
    @GetMapping("/api/stadiums/{id}/team-game-quote")
    public ApiResponse<uz.minipolya.minipolya_backend.dto.response.TeamGameQuoteResponse> teamGameQuote(
            @PathVariable UUID id,
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(
                    iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME) java.time.OffsetDateTime startsAt) {
        return ApiResponse.ok(gameService.teamGameQuote(id, startsAt));
    }

    /** T7: the free side's options — minimum (when offered) and full, player amounts. */
    @GetMapping("/api/games/{id}/join-quote")
    public ApiResponse<uz.minipolya.minipolya_backend.dto.response.TeamGameQuoteResponse> joinQuote(
            @PathVariable UUID id) {
        return ApiResponse.ok(gameService.joinQuote(id));
    }

    /**
     * A casual player's share, charged now to a saved card through ATMOS. {@code cardId} is
     * required: the hosted Payme/Click checkout that answered without one is gone.
     */
    @PostMapping("/api/games/{id}/pay")
    public ApiResponse<PaymentInitResponse> pay(@AuthenticationPrincipal UUID userId,
                                                @PathVariable UUID id,
                                                @RequestParam(required = false) UUID cardId) {
        if (cardId == null) {
            throw new BadRequestException("cardId is required");
        }
        return ApiResponse.ok(gameService.payForGameByCard(id, userId, cardId));
    }

    @PostMapping("/api/games/{id}/pay-remainder")
    public ApiResponse<GameDetailResponse> payRemainder(@AuthenticationPrincipal UUID userId,
                                                        @PathVariable UUID id,
                                                        @Valid @RequestBody PayGameRemainderRequest request) {
        gameService.payTeamRemainder(id, userId, request.getCardId());
        return ApiResponse.ok(gameService.getGameDetail(id, userId), "Remainder paid");
    }

    @PostMapping("/api/games/{id}/cash")
    public ApiResponse<GameDetailResponse> cash(@AuthenticationPrincipal UUID userId,
                                                @PathVariable UUID id,
                                                @Valid @RequestBody GameCashRequest request) {
        gameService.recordTeamCashRemainder(id, userId, request.getSide());
        return ApiResponse.ok(gameService.getGameDetail(id, userId), "Cash recorded");
    }

    /** T10: the stadium owner marks one team's remainder as not paid ("Toʻlanmadi"). */
    @PostMapping("/api/games/{id}/not-paid")
    public ApiResponse<GameDetailResponse> notPaid(@AuthenticationPrincipal UUID userId,
                                                   @PathVariable UUID id,
                                                   @Valid @RequestBody GameCashRequest request) {
        gameService.markTeamNotPaid(id, userId, request.getSide());
        return ApiResponse.ok(gameService.getGameDetail(id, userId), "Marked as not paid");
    }

    /** T10: the stadium owner undoes their mark on one team's remainder, until the end of its Tashkent day. */
    @DeleteMapping("/api/games/{id}/remainder-mark")
    public ApiResponse<GameDetailResponse> undoRemainderMark(@AuthenticationPrincipal UUID userId,
                                                             @PathVariable UUID id,
                                                             @RequestParam String side) {
        gameService.undoTeamRemainderMark(id, userId, side);
        return ApiResponse.ok(gameService.getGameDetail(id, userId), "Mark undone");
    }

    @PostMapping("/api/games/{id}/leave")
    public ApiResponse<Void> leave(@AuthenticationPrincipal UUID userId,
                                   @PathVariable UUID id) {
        gameService.leaveGame(id, userId);
        return ApiResponse.ok(null, "Left game");
    }

    @DeleteMapping("/api/games/{id}")
    public ApiResponse<Void> cancel(@AuthenticationPrincipal UUID userId,
                                    @PathVariable UUID id) {
        gameService.cancelGame(id, userId);
        return ApiResponse.ok(null, "Game cancelled");
    }
}
