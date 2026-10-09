package com.orderbhai.platform;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.http.client.JdkClientHttpRequestFactory;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class NotificationService {
    private static final Logger logger = LoggerFactory.getLogger(NotificationService.class);
    private final JdbcTemplate jdbc;
    private final RestClient restClient;
    private final String apiKey;
    private final String senderEmail;
    private final String senderName;
    private final String webAppUrl;

    public NotificationService(JdbcTemplate jdbc, RestClient.Builder builder,
                               @Value("${app.brevo.api-key:}") String apiKey,
                               @Value("${app.mail.from-email:}") String senderEmail,
                               @Value("${app.mail.from-name:OrderBhai}") String senderName,
                               @Value("${app.web-url:http://localhost:5173}") String webAppUrl) {
        this.jdbc = jdbc;
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(client);
        requestFactory.setReadTimeout(Duration.ofSeconds(5));
        this.restClient = builder.baseUrl("https://api.brevo.com/v3")
                .requestFactory(requestFactory).build();
        this.apiKey = apiKey;
        this.senderEmail = senderEmail;
        this.senderName = senderName;
        this.webAppUrl = webAppUrl.replaceAll("/+$", "");
    }

    public boolean isConfigured() {
        return !apiKey.isBlank() && !senderEmail.isBlank();
    }

    public void send(String email, String subject, String text) {
        if (!isConfigured()) {
            throw new IllegalStateException("Set BREVO_API_KEY and MAIL_FROM_EMAIL to send email");
        }
        try {
            restClient.post().uri("/smtp/email")
                    .header("api-key", apiKey)
                    .body(Map.of(
                            "sender", Map.of("name", senderName, "email", senderEmail),
                            "to", List.of(Map.of("email", email)),
                            "subject", subject,
                            "textContent", text))
                    .retrieve().toBodilessEntity();
        } catch (RestClientException exception) {
            throw new IllegalStateException("Brevo email delivery failed", exception);
        }
    }

    public String inviteUrl(String token) {
        return webAppUrl + "/?invite=" + token;
    }

    public void sendLowStockAlert(UUID shopId, UUID productId, String productName, int stock, int threshold) {
        if (!isConfigured()) return;
        Map<String, Object> owner = jdbc.query("""
                select u.email, s.name shop_name
                from shop_members sm join users u on u.id = sm.user_id
                join shops s on s.id = sm.shop_id
                where sm.shop_id = ? and sm.role = 'OWNER' and u.email is not null and s.deleted_at is null
                order by sm.created_at limit 1
                """, rs -> rs.next() ? Map.of("email", rs.getString("email"), "shop", rs.getString("shop_name")) : null,
                shopId);
        if (owner == null) return;
        String type = "LOW_STOCK:" + productId;
        Boolean notified = jdbc.queryForObject("""
                select exists(select 1 from notification_log
                              where shop_id = ? and recipient = ? and notification_type = ?
                                and sent_at > now() - interval '24 hours')
                """, Boolean.class, shopId, owner.get("email"), type);
        if (Boolean.TRUE.equals(notified)) return;
        try {
            send((String) owner.get("email"), "Low stock: " + productName,
                    "Your product \"" + productName + "\" at " + owner.get("shop")
                            + " has " + stock + " units remaining (alert threshold: " + threshold + ").");
            jdbc.update("""
                    insert into notification_log(shop_id, recipient, notification_type)
                    values (?, ?, ?)
                    """, shopId, owner.get("email"), type);
        } catch (RuntimeException exception) {
            logger.error("Unable to send low-stock notification for product {}", productId, exception);
        }
    }

    public void sendWelcome(UUID shopId, String email, String shopName) {
        if (!isConfigured() || email == null || email.isBlank()) return;
        Boolean alreadySent = jdbc.queryForObject("""
                select exists(select 1 from notification_log
                              where shop_id = ? and recipient = ? and notification_type = 'WELCOME')
                """, Boolean.class, shopId, email);
        if (Boolean.TRUE.equals(alreadySent)) return;
        try {
            send(email, "Welcome to OrderBhai",
                    "Your shop \"" + shopName + "\" is ready. Start by adding products and recording orders.");
            jdbc.update("""
                    insert into notification_log(shop_id, recipient, notification_type)
                    values (?, ?, 'WELCOME')
                    """, shopId, email);
        } catch (RuntimeException exception) {
            logger.error("Unable to send welcome email for shop {}", shopId, exception);
        }
    }

    public void warnPlanLimit(UUID shopId) {
        if (!isConfigured()) return;
        Map<String, Object> details = jdbc.query("""
                select u.email, p.monthly_order_limit, s.name shop_name
                from shops s join shop_members sm on sm.shop_id = s.id and sm.role = 'OWNER'
                join users u on u.id = sm.user_id
                left join subscriptions sub on sub.shop_id = s.id and sub.status in ('ACTIVE', 'PAST_DUE')
                left join plans p on p.code = sub.plan_code
                where s.id = ? and s.deleted_at is null and u.email is not null
                order by sub.created_at desc nulls last limit 1
                """, rs -> rs.next() ? Map.of(
                "email", rs.getString("email"),
                "limit", rs.getObject("monthly_order_limit") == null ? -1 : rs.getInt("monthly_order_limit"),
                "shop", rs.getString("shop_name")) : null, shopId);
        if (details == null) return;
        int limit = (Integer) details.get("limit");
        if (limit <= 0) return;
        Long count = jdbc.queryForObject("""
                select count(*) from orders where shop_id = ?
                  and created_at >= (date_trunc('month', now() at time zone 'Asia/Dhaka') at time zone 'Asia/Dhaka')
                """, Long.class, shopId);
        if (count == null || count < Math.ceil(limit * 0.8)) return;
        String month = java.time.YearMonth.now(java.time.ZoneId.of("Asia/Dhaka")).toString();
        String type = "PLAN_LIMIT:" + month;
        Boolean alreadySent = jdbc.queryForObject("""
                select exists(select 1 from notification_log
                              where shop_id = ? and recipient = ? and notification_type = ?)
                """, Boolean.class, shopId, details.get("email"), type);
        if (Boolean.TRUE.equals(alreadySent)) return;
        try {
            send((String) details.get("email"), "You are approaching your OrderBhai plan limit",
                    "Shop \"" + details.get("shop") + "\" has used " + count + " of " + limit
                            + " monthly orders. Review your plan before you reach the limit.");
            jdbc.update("""
                    insert into notification_log(shop_id, recipient, notification_type)
                    values (?, ?, ?)
                    """, shopId, details.get("email"), type);
        } catch (RuntimeException exception) {
            logger.error("Unable to send plan-limit notification for shop {}", shopId, exception);
        }
    }

    @Scheduled(cron = "0 0 8 * * *", zone = "Asia/Dhaka")
    public void sendDailySummaries() {
        if (!isConfigured()) return;
        List<Map<String, Object>> shops = jdbc.queryForList("""
                select s.id shop_id, s.name shop_name, u.email
                from shops s join shop_settings ss on ss.shop_id = s.id and ss.daily_summary_enabled
                join shop_members sm on sm.shop_id = s.id and sm.role = 'OWNER'
                join users u on u.id = sm.user_id
                where s.deleted_at is null and u.email is not null
                """);
        for (Map<String, Object> shop : shops) {
            UUID shopId = (UUID) shop.get("shop_id");
            try {
                Map<String, Object> stats = jdbc.queryForMap("""
                        select count(*) orders, coalesce(sum(subtotal_paisa - discount_paisa), 0) revenue_paisa
                        from orders where shop_id = ?
                          and created_at >= (date_trunc('day', now() at time zone 'Asia/Dhaka')
                                             at time zone 'Asia/Dhaka')
                        """, shopId);
                send((String) shop.get("email"), "Your OrderBhai daily summary",
                        "Shop: " + shop.get("shop_name") + "\nOrders today: " + stats.get("orders")
                                + "\nRevenue (paisa): " + stats.get("revenue_paisa"));
                jdbc.update("""
                        insert into notification_log(shop_id, recipient, notification_type)
                        values (?, ?, 'DAILY_SUMMARY')
                        """, shopId, shop.get("email"));
            } catch (RuntimeException exception) {
                logger.error("Unable to send daily summary for shop {}", shopId, exception);
            }
        }
    }

    @Scheduled(cron = "0 15 8 * * *", zone = "Asia/Dhaka")
    public void sendRenewalReminders() {
        jdbc.update("""
                update subscriptions set status = 'PAST_DUE', grace_until = renews_at + interval '7 days'
                where status = 'ACTIVE' and renews_at is not null and renews_at < now()
                """);
        jdbc.update("""
                update subscriptions set status = 'EXPIRED'
                where status = 'PAST_DUE' and grace_until is not null and grace_until < now()
                """);
        if (!isConfigured()) return;
        List<Map<String, Object>> due = jdbc.queryForList("""
                select sub.id subscription_id, sub.shop_id, s.name shop_name, u.email,
                       sub.renews_at::date renews_on, sub.status,
                       case when sub.status = 'PAST_DUE' then 'GRACE'
                            else sub.renews_at::date::text end reminder_type
                from subscriptions sub join shops s on s.id = sub.shop_id
                join shop_members sm on sm.shop_id = s.id and sm.role = 'OWNER'
                join users u on u.id = sm.user_id
                where ((sub.status = 'ACTIVE' and sub.renews_at::date between current_date and current_date + 7)
                       or (sub.status = 'PAST_DUE' and sub.grace_until > now()))
                  and s.deleted_at is null and u.email is not null
                  and not exists (select 1 from renewal_reminders rr
                                  where rr.subscription_id = sub.id
                                    and rr.reminder_type = case when sub.status = 'PAST_DUE' then 'GRACE'
                                                                else sub.renews_at::date::text end)
                """);
        for (Map<String, Object> row : due) {
            UUID subscriptionId = (UUID) row.get("subscription_id");
            String reminderType = row.get("reminder_type").toString();
            try {
                send((String) row.get("email"), "OrderBhai plan renewal reminder",
                        "Your subscription for " + row.get("shop_name")
                                + ("PAST_DUE".equals(row.get("status"))
                                ? " is past due and is in the 7-day grace period."
                                : " renews on " + row.get("renews_on") + ".")
                                + " Contact support if you need help.");
                jdbc.update("insert into renewal_reminders(subscription_id, reminder_type) values (?, ?)",
                        subscriptionId, reminderType);
            } catch (RuntimeException exception) {
                logger.error("Unable to send renewal reminder for subscription {}", subscriptionId, exception);
            }
        }
    }
}
