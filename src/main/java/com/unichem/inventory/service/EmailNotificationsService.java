package com.unichem.inventory.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unichem.inventory.domain.AppSetting;
import com.unichem.inventory.domain.AppUser;
import com.unichem.inventory.domain.EmailOutbox;
import com.unichem.inventory.repo.AppSettingRepository;
import com.unichem.inventory.repo.AppUserRepository;
import com.unichem.inventory.repo.EmailOutboxRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.regex.Pattern;

/** Backend-owned email notification configuration, recipient preview and outbox. */
@Service
public class EmailNotificationsService {
    private static final String CONFIG_KEY = "emailNotifications";
    private static final Pattern EMAIL = Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");

    private final AppSettingRepository settings;
    private final AppUserRepository users;
    private final EmailOutboxRepository outbox;
    private final CurrentUserService current;
    private final ObjectMapper mapper;

    public EmailNotificationsService(AppSettingRepository settings, AppUserRepository users,
                                     EmailOutboxRepository outbox, CurrentUserService current,
                                     ObjectMapper mapper) {
        this.settings = settings;
        this.users = users;
        this.outbox = outbox;
        this.current = current;
        this.mapper = mapper;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> config() {
        Map<String, Object> base = readJson(CONFIG_KEY, new TypeReference<>() {});
        Map<String, Object> result = new LinkedHashMap<>(base);
        result.putIfAbsent("notificationContacts", readJson("notificationContacts", new TypeReference<List<Map<String, Object>>>() {}));
        return result;
    }

    @Transactional
    public Map<String, Object> saveConfig(Map<String, Object> body) {
        Map<String, Object> incoming = body == null ? Map.of() : body;
        validateEmails(incoming);
        AppSetting s = settings.findById(CONFIG_KEY).orElseGet(() -> {
            AppSetting n = new AppSetting();
            n.setKey(CONFIG_KEY);
            return n;
        });
        try {
            s.setValue(mapper.writeValueAsString(incoming));
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid email notification configuration JSON");
        }
        s.setUpdatedAt(OffsetDateTime.now());
        s.setUpdatedBy(currentUsernameOrSystem());
        settings.save(s);
        return config();
    }

    @Transactional(readOnly = true)
    public Map<String, Object> options() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("events", readJson("emailEventOptions", new TypeReference<List<Map<String, Object>>>() {}));
        result.put("recipientGroups", readJson("emailRecipientGroupOptions", new TypeReference<List<Map<String, Object>>>() {}));
        result.put("weeklyRecipients", readJson("weeklyRecipientOptions", new TypeReference<List<Map<String, Object>>>() {}));
        result.put("weeklyContents", readJson("weeklyContentOptions", new TypeReference<List<Map<String, Object>>>() {}));
        result.put("sendUsing", List.of(
                Map.of("key", "outlook", "label", "Outlook / mail app"),
                Map.of("key", "company", "label", "Company email service")
        ));
        result.put("weeklyDays", List.of("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"));
        return result;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> preview(String event, String businessDivision, String plant) {
        Map<String, Object> cfg = config();
        List<String> groups = stringList(cfg.get("recipientGroups"));
        List<Map<String, Object>> recipients = recipients(cfg, groups, businessDivision, plant);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("event", event);
        result.put("businessDivision", businessDivision);
        result.put("plant", plant);
        result.put("recipients", recipients);
        result.put("email", recipients.stream().map(r -> String.valueOf(r.get("email"))).filter(s -> !s.isBlank()).collect(java.util.stream.Collectors.joining(", ")));
        result.put("name", recipients.stream().map(r -> String.valueOf(r.get("name"))).filter(s -> !s.isBlank()).collect(java.util.stream.Collectors.joining(", ")));
        result.put("why", recipients.stream().map(r -> String.valueOf(r.get("why"))).filter(s -> !s.isBlank()).distinct().collect(java.util.stream.Collectors.joining(", ")));
        result.put("nobodyWouldBeNotified", recipients.isEmpty());
        result.put("message", recipients.isEmpty() ? "Nobody would be notified — add email users or Notification Contacts." : "Recipients calculated by backend.");
        return result;
    }

    @Transactional
    public EmailOutbox sendNow(String event, String businessDivision, String plant, String subject) {
        Map<String, Object> preview = preview(event, businessDivision, plant);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> recipients = (List<Map<String, Object>>) preview.get("recipients");
        List<String> to = recipients.stream().map(r -> str(r.get("email"))).filter(s -> !s.isBlank()).distinct().toList();
        Map<String, Object> cfg = config();
        String cc = str(cfg.get("alwaysCopy"));
        if (cfg.get("delivery") instanceof Map<?, ?> delivery) {
            cc = str(delivery.get("alwaysCopy"));
        }
        if (cc != null && !cc.isBlank() && !EMAIL.matcher(cc).matches()) {
            throw new IllegalArgumentException("Invalid always-copy email address");
        }
        String effectiveSubject = subject != null && !subject.isBlank() ? subject : "Status update";
        EmailOutbox row = new EmailOutbox();
        row.setEvent(event);
        row.setAt(OffsetDateTime.now());
        row.setToAddress(String.join(", ", to));
        row.setCc(cc == null ? "" : cc);
        row.setSubject(effectiveSubject);
        row.setBody(String.valueOf(preview.get("message")));
        row.setStatus(to.isEmpty() ? "PENDING" : "QUEUED");
        row.setByUser(currentUsernameOrSystem());
        row.setMailto(mailto(row));
        return outbox.save(row);
    }

    @Transactional(readOnly = true)
    public List<EmailOutbox> outbox(String q) {
        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        return outbox.findAllByOrderByAtDesc().stream().filter(o -> needle.isEmpty()
                || str(o.getEvent()).toLowerCase(Locale.ROOT).contains(needle)
                || str(o.getToAddress()).toLowerCase(Locale.ROOT).contains(needle)
                || str(o.getCc()).toLowerCase(Locale.ROOT).contains(needle)
                || str(o.getSubject()).toLowerCase(Locale.ROOT).contains(needle)
                || str(o.getStatus()).toLowerCase(Locale.ROOT).contains(needle)
                || str(o.getByUser()).toLowerCase(Locale.ROOT).contains(needle)).toList();
    }

    @Transactional
    public void deleteOutbox(Long id) {
        outbox.deleteById(id);
    }

    public String outboxCsv(List<EmailOutbox> rows) {
        StringBuilder sb = new StringBuilder("When,Event,To,CC,Subject,Status,By\n");
        for (EmailOutbox o : rows) {
            sb.append(csv(str(o.getAt()))).append(',')
                    .append(csv(str(o.getEvent()))).append(',')
                    .append(csv(str(o.getToAddress()))).append(',')
                    .append(csv(str(o.getCc()))).append(',')
                    .append(csv(str(o.getSubject()))).append(',')
                    .append(csv(str(o.getStatus()))).append(',')
                    .append(csv(str(o.getByUser()))).append('\n');
        }
        return sb.toString();
    }

    private List<Map<String, Object>> recipients(Map<String, Object> cfg, List<String> groups,
                                                 String businessDivision, String plant) {
        Map<String, Map<String, Object>> byEmail = new LinkedHashMap<>();
        List<AppUser> appUsers = users.findAll().stream().filter(AppUser::isActive).toList();

        if (groups.contains("notificationContacts")) {
            List<Map<String, Object>> contacts = objectList(cfg.get("notificationContacts"));
            for (Map<String, Object> c : contacts) {
                String email = str(c.get("email"));
                if (!email.isBlank() && scopeMatches(c, businessDivision, plant)) {
                    add(byEmail, email, str(c.get("name")), "Notification Contacts", c);
                }
            }
        }
        for (AppUser u : appUsers) {
            String email = str(u.getEmail());
            if (email.isBlank()) continue;
            boolean scope = scopeMatches(u, businessDivision, plant);
            String role = lower(u.getRoleCode() + " " + u.getDepartment() + " " + u.getFunctionName() + " " + u.getDesignation());
            if (groups.contains("approversOfLevel") && scope && (role.contains("approv") || role.contains("admin") || u.isScopeAll())) {
                addUser(byEmail, u, "Approvers of the level");
            }
            if (groups.contains("plannersOfBusinessDivision") && scope && role.contains("planner")) {
                addUser(byEmail, u, "Planners of the business division");
            }
            if (groups.contains("businessDivisionHead") && scope && role.contains("head")) {
                addUser(byEmail, u, "Business Division Head");
            }
            if (groups.contains("plantUnitHead") && scope && role.contains("head")) {
                addUser(byEmail, u, "Plant / Unit Head");
            }
        }
        return new ArrayList<>(byEmail.values());
    }

    private boolean scopeMatches(AppUser u, String businessDivision, String plant) {
        if (u.isScopeAll()) return true;
        boolean buMatch = businessDivision == null || businessDivision.isBlank() || "All".equalsIgnoreCase(businessDivision)
                || u.getScopeBus().stream().anyMatch(b -> b.equalsIgnoreCase(businessDivision));
        boolean plantMatch = plant == null || plant.isBlank() || "All".equalsIgnoreCase(plant)
                || u.getScopeUnits().stream().anyMatch(p -> p.equalsIgnoreCase(plant));
        return buMatch && plantMatch;
    }

    private boolean scopeMatches(Map<String, Object> c, String businessDivision, String plant) {
        String scope = lower(str(c.get("scope")) + " " + str(c.get("businessDivision")) + " " + str(c.get("buCode")) + " " + str(c.get("plant")));
        if (scope.isBlank() || scope.contains("all")) return true;
        boolean buMatch = businessDivision == null || businessDivision.isBlank() || scope.contains(businessDivision.toLowerCase(Locale.ROOT));
        boolean plantMatch = plant == null || plant.isBlank() || scope.contains(plant.toLowerCase(Locale.ROOT));
        return buMatch && plantMatch;
    }

    private void addUser(Map<String, Map<String, Object>> byEmail, AppUser u, String why) {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("username", u.getUsername());
        extra.put("roleCode", u.getRoleCode());
        add(byEmail, u.getEmail(), u.getName(), why, extra);
    }

    private void add(Map<String, Map<String, Object>> byEmail, String email, String name, String why, Map<String, Object> extra) {
        String key = email.trim().toLowerCase(Locale.ROOT);
        Map<String, Object> row = byEmail.computeIfAbsent(key, k -> {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("email", email.trim());
            r.put("name", name == null ? "" : name);
            r.put("why", new ArrayList<String>());
            return r;
        });
        @SuppressWarnings("unchecked")
        List<String> whyList = (List<String>) row.get("why");
        if (!whyList.contains(why)) whyList.add(why);
        if (extra != null) extra.forEach((k, v) -> row.putIfAbsent(k, v));
    }

    private void validateEmails(Object value) {
        if (value instanceof Map<?, ?> map) {
            map.forEach((k, v) -> validateEmails(v));
        } else if (value instanceof List<?> list) {
            list.forEach(this::validateEmails);
        } else if (value instanceof String s && s != null && !s.isBlank()) {
            // Only validate values that look like email lists in known email fields.
            if (s.contains("@")) {
                for (String part : s.split("[,;]")) {
                    String email = part.trim();
                    if (!email.isEmpty() && !EMAIL.matcher(email).matches()) {
                        throw new IllegalArgumentException("Invalid email address: " + email);
                    }
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private <T> T readJson(String key, TypeReference<T> type) {
        String raw = settings.findById(key).map(AppSetting::getValue).orElse("[]");
        if (raw == null || raw.isBlank()) return (T) (type.getType().toString().contains("List") ? List.of() : Map.of());
        try { return mapper.readValue(raw, type); } catch (Exception e) { return (T) (type.getType().toString().contains("List") ? List.of() : Map.of()); }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> objectList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().filter(x -> x instanceof Map).map(x -> (Map<String, Object>) x).toList();
        }
        return List.of();
    }

    @SuppressWarnings("unchecked")
    private List<String> stringList(Object value) {
        if (value instanceof List<?> list) return list.stream().map(String::valueOf).toList();
        return List.of();
    }

    private String mailto(EmailOutbox o) {
        String to = URLEncoder.encode(str(o.getToAddress()), StandardCharsets.UTF_8).replace("+", "%20");
        String subject = URLEncoder.encode(str(o.getSubject()), StandardCharsets.UTF_8).replace("+", "%20");
        String cc = URLEncoder.encode(str(o.getCc()), StandardCharsets.UTF_8).replace("+", "%20");
        return "mailto:" + to + "?subject=" + subject + (cc.isBlank() ? "" : "&cc=" + cc);
    }

    private static String csv(String s) {
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
    private static String lower(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }
    private String currentUsernameOrSystem() { return current.username().orElse("system"); }
}
