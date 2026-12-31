package com.gxp.appstudio.service;

import com.gxp.appstudio.domain.Notification;
import com.gxp.appstudio.domain.NotificationRepository;
import com.gxp.appstudio.domain.UserAccount;
import com.gxp.appstudio.domain.UserAccountRepository;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Messages in the application. E-mail, Teams and SMS need a gateway and are not sent. */
@Service
public class NotificationService {

    private final NotificationRepository notifications;
    private final UserAccountRepository users;
    private final Clock clock;

    public NotificationService(NotificationRepository notifications, UserAccountRepository users, Clock clock) {
        this.notifications = notifications;
        this.users = users;
        this.clock = clock;
    }

    /** @param to a user ID, or the name of a role for everyone who holds it */
    @Transactional
    public int send(String to, String kind, String message, String recordId) {
        List<UserAccount> people = users.findById(to).map(List::of).orElseGet(() -> users.findByStatusOrderByName("Active").stream().filter(user -> user.roles.contains(to)).toList());
        for (UserAccount user : people) {
            Notification item = new Notification();
            item.userId = user.id;
            item.at = clock.instant();
            item.kind = kind;
            item.message = message.length() > 1000 ? message.substring(0, 1000) : message;
            item.recordId = recordId;
            notifications.save(item);
        }
        return people.size();
    }

    @Transactional(readOnly = true)
    public List<Notification> of(String user) {
        return notifications.findTop100ByUserIdOrderByAtDescIdDesc(user);
    }

    @Transactional(readOnly = true)
    public long unread(String user) {
        return notifications.countByUserIdAndRead(user, false);
    }

    @Transactional
    public void markAllRead(String user) {
        notifications.markAllRead(user);
    }
}
