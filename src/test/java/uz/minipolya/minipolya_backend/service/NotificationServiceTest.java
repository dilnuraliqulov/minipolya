package uz.minipolya.minipolya_backend.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import uz.minipolya.minipolya_backend.dto.response.NotificationResponse;
import uz.minipolya.minipolya_backend.entity.Notification;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.mapper.NotificationMapper;
import uz.minipolya.minipolya_backend.repository.NotificationRepository;
import uz.minipolya.minipolya_backend.repository.UserRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotificationServiceTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID NOTIFICATION_ID = UUID.randomUUID();
    private static final UUID BOOKING_REFERENCE_ID = UUID.randomUUID();
    private static final UUID GAME_REFERENCE_ID = UUID.randomUUID();

    private NotificationRepository notificationRepository;
    private UserRepository userRepository;
    private TelegramBotService telegramBotService;
    private NotificationMapper notificationMapper;
    private NotificationService service;
    private uz.minipolya.minipolya_backend.telegram.BookingNotices bookingNotices;

    @BeforeEach
    void setUp() {
        notificationRepository = mock(NotificationRepository.class);
        userRepository = mock(UserRepository.class);
        telegramBotService = mock(TelegramBotService.class);
        notificationMapper = mock(NotificationMapper.class);
        service = new NotificationService(notificationRepository, userRepository,
                telegramBotService, notificationMapper,
                bookingNotices = mock(uz.minipolya.minipolya_backend.telegram.BookingNotices.class),
                mock(org.springframework.transaction.PlatformTransactionManager.class));
    }

    @Test
    void notifyCreatesNotificationWithCorrectFields() {
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(User.builder().id(USER_ID).name("Player").build()));
        when(notificationRepository.save(any(Notification.class))).thenAnswer(inv -> inv.getArgument(0));

        Notification result = service.notify(USER_ID, Notification.Type.BOOKING_CONFIRMED, "Title", "Body",
                Notification.ReferenceType.BOOKING, BOOKING_REFERENCE_ID);

        assertThat(result.getUserId()).isEqualTo(USER_ID);
        assertThat(result.getType()).isEqualTo(Notification.Type.BOOKING_CONFIRMED);
        assertThat(result.getTitle()).isEqualTo("Title");
        assertThat(result.getReferenceType()).isEqualTo(Notification.ReferenceType.BOOKING);
        assertThat(result.getReferenceId()).isEqualTo(BOOKING_REFERENCE_ID);
        assertThat(result.isSentViaTelegram()).isFalse();
    }

    /**
     * Inside a transaction nothing is saved or sent until it commits — so no second connection
     * is taken while the caller holds row locks — and nothing at all when it rolls back.
     */
    @Test
    void insideATransactionTheNotificationWaitsForTheCommitAndIsDroppedOnRollback() {
        when(userRepository.findById(USER_ID))
                .thenReturn(Optional.of(User.builder().id(USER_ID).name("Player").telegramId(123456L).build()));
        when(notificationRepository.save(any(Notification.class))).thenAnswer(inv -> inv.getArgument(0));
        when(telegramBotService.sendMessage(anyLong(), anyString())).thenReturn(true);

        List<org.springframework.transaction.support.TransactionSynchronization> committed = inTransaction(() ->
                assertThat(service.notify(USER_ID, Notification.Type.GAME_CONFIRMED, "T", "B",
                        Notification.ReferenceType.GAME, GAME_REFERENCE_ID)).isNull());
        verify(notificationRepository, org.mockito.Mockito.never()).save(any(Notification.class));
        verify(telegramBotService, org.mockito.Mockito.never()).sendMessage(anyLong(), anyString());

        committed.forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);
        verify(notificationRepository, org.mockito.Mockito.atLeastOnce()).save(any(Notification.class));
        verify(telegramBotService).sendMessage(anyLong(), anyString());

        // Rolled back: the registered work is simply never run.
        org.mockito.Mockito.clearInvocations(notificationRepository, telegramBotService);
        inTransaction(() -> service.notify(USER_ID, Notification.Type.GAME_CONFIRMED, "T", "B",
                Notification.ReferenceType.GAME, GAME_REFERENCE_ID));
        verify(notificationRepository, org.mockito.Mockito.never()).save(any(Notification.class));
        verify(telegramBotService, org.mockito.Mockito.never()).sendMessage(anyLong(), anyString());
    }

    @Test
    void aFailureAfterTheCommitIsLoggedNotThrown() {
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(User.builder().id(USER_ID).name("Player").build()));
        when(notificationRepository.save(any(Notification.class))).thenThrow(new IllegalStateException("db down"));

        List<org.springframework.transaction.support.TransactionSynchronization> committed = inTransaction(() ->
                service.notify(USER_ID, Notification.Type.GAME_CONFIRMED, "T", "B",
                        Notification.ReferenceType.GAME, GAME_REFERENCE_ID));

        org.assertj.core.api.Assertions.assertThatCode(() -> committed.forEach(
                org.springframework.transaction.support.TransactionSynchronization::afterCommit))
                .doesNotThrowAnyException();
    }

    /** Runs {@code work} as if inside a transaction; returns what it registered for after the commit. */
    private static List<org.springframework.transaction.support.TransactionSynchronization> inTransaction(Runnable work) {
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            work.run();
            return List.copyOf(org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations());
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(false);
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void notifyPushesViaTelegramWhenUserHasChatId() {
        when(userRepository.findById(USER_ID))
                .thenReturn(Optional.of(User.builder().id(USER_ID).name("Player").telegramId(123456L).build()));
        when(notificationRepository.save(any(Notification.class))).thenAnswer(inv -> inv.getArgument(0));
        when(telegramBotService.sendMessage(anyLong(), anyString())).thenReturn(true);

        Notification result = service.notify(USER_ID, Notification.Type.GAME_CONFIRMED, "T", "B",
                Notification.ReferenceType.GAME, GAME_REFERENCE_ID);

        assertThat(result.isSentViaTelegram()).isTrue();
        verify(telegramBotService).sendMessage(anyLong(), anyString());
    }

    @Test
    void aBookingMessageIsWrittenInTheUsersLanguageAndSentWithItsButtons() {
        uz.minipolya.minipolya_backend.entity.Booking booking = uz.minipolya.minipolya_backend.entity.Booking.builder()
                .id(BOOKING_REFERENCE_ID).user(User.builder().id(USER_ID).build()).build();
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(
                User.builder().id(USER_ID).name("Player").telegramId(123456L).language("ru").build()));
        when(notificationRepository.save(any(Notification.class))).thenAnswer(inv -> inv.getArgument(0));
        when(bookingNotices.confirmed(booking)).thenReturn(lang -> new uz.minipolya.minipolya_backend.telegram
                .BookingNotices.Notice("title-" + lang, "<b>body</b>-" + lang, null, null));
        when(telegramBotService.sendNotice(anyLong(), any())).thenReturn(true);

        service.bookingConfirmed(booking);

        org.mockito.ArgumentCaptor<Notification> saved = org.mockito.ArgumentCaptor.forClass(Notification.class);
        verify(notificationRepository, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        assertThat(saved.getValue().getTitle()).isEqualTo("title-ru");
        assertThat(saved.getValue().getMessage()).isEqualTo("body-ru");
        assertThat(saved.getValue().getReferenceId()).isEqualTo(BOOKING_REFERENCE_ID);
        assertThat(saved.getValue().isSentViaTelegram()).isTrue();
        verify(telegramBotService).sendNotice(org.mockito.ArgumentMatchers.eq(123456L),
                org.mockito.ArgumentMatchers.argThat(n -> n.html().equals("<b>body</b>-ru")));
    }

    @Test
    void getNotificationsReturnsMappedPage() {
        when(notificationRepository.findByUserIdOrderByCreatedAtDesc(any(), any()))
                .thenReturn(new PageImpl<>(List.of(new Notification())));
        when(notificationMapper.toResponse(any())).thenReturn(new NotificationResponse());

        assertThat(service.getNotifications(USER_ID, Pageable.ofSize(20)).getContent()).hasSize(1);
    }

    @Test
    void getUnreadCountReturnsRepositoryCount() {
        when(notificationRepository.countByUserIdAndIsReadFalse(USER_ID)).thenReturn(5);

        assertThat(service.getUnreadCount(USER_ID)).isEqualTo(5);
    }

    @Test
    void markAsReadFlagsNotification() {
        Notification notification = Notification.builder().id(NOTIFICATION_ID).userId(USER_ID).isRead(false).build();
        when(notificationRepository.findById(NOTIFICATION_ID)).thenReturn(Optional.of(notification));
        when(notificationRepository.save(any(Notification.class))).thenAnswer(inv -> inv.getArgument(0));

        service.markAsRead(NOTIFICATION_ID, USER_ID);

        assertThat(notification.isRead()).isTrue();
    }

    @Test
    void markAllAsReadDelegatesToRepository() {
        service.markAllAsRead(USER_ID);

        verify(notificationRepository).markAllAsRead(USER_ID);
    }
}
