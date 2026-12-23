package org.example;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import jakarta.servlet.http.HttpSession;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.LocalDateTime;
import java.sql.Timestamp;
import java.math.BigDecimal;

@Controller
@RequestMapping("/organizer")
public class OrganizerController {

    @Autowired
    private JdbcTemplate jdbc;

    // 3-5. Создание и редактирование мероприятий
    @GetMapping("/events")
    public String myEvents(@RequestParam(defaultValue = "false") boolean archive, HttpSession session, Model model) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";
        if (!Integer.valueOf(2).equals(session.getAttribute("roleId"))) return "redirect:/";

        String sql = "SELECT e.ID, e.TITLE, e.IMAGE_URL, e.CATEGORY_ID, e.VENUE_ID, e.HALL_ID, e.CANCELLED, e.EVENT_DATE, e.EVENT_END_DATE, oe.ORGANIZER_ID, CAST(SUBSTRING(e.DESCRIPTION FROM 1 FOR 2000) AS VARCHAR(2000)) AS DESCRIPTION, oe.PRICE, c.NAME AS CATEGORY_NAME, v.NAME AS VENUE_NAME " +
                "FROM EVENTS e JOIN ORGANIZER_EVENTS oe ON e.ID = oe.EVENT_ID " +
                "JOIN CATEGORIES c ON e.CATEGORY_ID = c.ID JOIN VENUES v ON e.VENUE_ID = v.ID " +
                "WHERE oe.ORGANIZER_ID = ? AND " + (archive ?
                "(COALESCE(e.EVENT_END_DATE, e.EVENT_DATE) IS NULL OR NOT (" + MainController.ACTIVE_TIME + "))" : MainController.ACTIVE_TIME);
        model.addAttribute("events", MainController.groupEvents(jdbc.queryForList(sql + " ORDER BY e.EVENT_DATE, e.ID", userId)));
        model.addAttribute("archive", archive);
        model.addAttribute("categories", jdbc.queryForList("SELECT ID, NAME FROM CATEGORIES ORDER BY NAME"));
        model.addAttribute("halls", jdbc.queryForList("SELECT h.ID, h.VENUE_ID, h.NAME, v.NAME AS VENUE_NAME FROM HALLS h JOIN VENUES v ON v.ID = h.VENUE_ID ORDER BY v.NAME, h.NAME"));
        model.addAttribute("venues", jdbc.queryForList("SELECT ID, NAME, CITY FROM VENUES ORDER BY NAME"));
        return "organizer/events";
    }

    @Transactional
    @PostMapping("/events/create")
    public String createEvent(@RequestParam String title, @RequestParam String description,
                              @RequestParam Integer categoryId, @RequestParam Integer venueId, @RequestParam(required = false) Integer hallId,
                              @RequestParam(defaultValue = "") String imageUrl,
                              @RequestParam String mode, @RequestParam(required = false) String fromDate,
                              @RequestParam(required = false) String toDate, @RequestParam(required = false) String startTime,
                              @RequestParam(required = false) String endTime, @RequestParam(required = false) List<String> sessionDate,
                              @RequestParam(required = false) List<String> sessionStart, @RequestParam(required = false) List<String> sessionEnd,
                              @RequestParam BigDecimal price, HttpSession session, RedirectAttributes redirect) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";
        if (!Integer.valueOf(2).equals(session.getAttribute("roleId"))) return "redirect:/";

        List<LocalDateTime[]> sessions = new ArrayList<>();
        try {
            if ("repeat".equals(mode)) {
                LocalDate from = LocalDate.parse(fromDate), to = LocalDate.parse(toDate);
                if (to.isBefore(from) || to.isAfter(from.plusDays(99))) throw new IllegalArgumentException();
                for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
                    sessions.add(new LocalDateTime[]{day.atTime(LocalTime.parse(startTime)), day.atTime(LocalTime.parse(endTime))});
                }
            } else if ("custom".equals(mode)) {
                if (sessionDate == null || sessionStart == null || sessionEnd == null || sessionDate.isEmpty() ||
                        sessionDate.size() > 100 || sessionDate.size() != sessionStart.size() || sessionDate.size() != sessionEnd.size())
                    throw new IllegalArgumentException();
                for (int i = 0; i < sessionDate.size(); i++) {
                    LocalDate day = LocalDate.parse(sessionDate.get(i));
                    sessions.add(new LocalDateTime[]{day.atTime(LocalTime.parse(sessionStart.get(i))), day.atTime(LocalTime.parse(sessionEnd.get(i)))});
                }
            } else throw new IllegalArgumentException();
            HashSet<LocalDateTime> starts = new HashSet<>();
            LocalDateTime now = LocalDateTime.now();
            for (LocalDateTime[] slot : sessions) {
                if (!slot[0].isAfter(now) || !slot[1].isAfter(slot[0]) || !starts.add(slot[0])) throw new IllegalArgumentException();
            }
        } catch (DateTimeException | IllegalArgumentException | NullPointerException e) {
            redirect.addFlashAttribute("error", "Проверьте расписание: начало в будущем, окончание позже начала, до 100 сеансов без повторов.");
            return "redirect:/organizer/events";
        }
        if (imageUrl.length() > 255 || title.isBlank() || title.length() > 150 || description.length() > 2000 || price.signum() < 0 ||
                price.compareTo(new BigDecimal("99999999.99")) > 0 || price.stripTrailingZeros().scale() > 2) {
            redirect.addFlashAttribute("error", "Проверьте название, описание и цену билета.");
            return "redirect:/organizer/events";
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM CATEGORIES WHERE ID = ?", Integer.class, categoryId) == 0 ||
                jdbc.queryForObject("SELECT COUNT(*) FROM VENUES WHERE ID = ?", Integer.class, venueId) == 0) {
            redirect.addFlashAttribute("error", "Выберите существующую категорию и площадку.");
            return "redirect:/organizer/events";
        }

        if (hallId != null && jdbc.queryForObject("SELECT COUNT(*) FROM HALLS WHERE ID = ? AND VENUE_ID = ?", Integer.class, hallId, venueId) == 0) {
            redirect.addFlashAttribute("error", "Зал не относится к выбранной площадке.");
            return "redirect:/organizer/events";
        }
        String sql = "INSERT INTO EVENTS (ID, CATEGORY_ID, TITLE, DESCRIPTION, VENUE_ID, EVENT_DATE, EVENT_END_DATE, HALL_ID, IMAGE_URL) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        String orgSql = "INSERT INTO ORGANIZER_EVENTS (ORGANIZER_ID, EVENT_ID, PRICE) VALUES (?, ?, ?)";
        for (LocalDateTime[] slot : sessions) {
            Integer eventId;
            do {
                eventId = jdbc.queryForObject("SELECT GEN_ID(GEN_EVENTS_ID, 1) FROM RDB$DATABASE", Integer.class);
            } while (jdbc.queryForObject("SELECT COUNT(*) FROM EVENTS WHERE ID = ?", Integer.class, eventId) > 0);
            jdbc.update(sql, eventId, categoryId, title.trim(), description, venueId, Timestamp.valueOf(slot[0]), Timestamp.valueOf(slot[1]), hallId, imageUrl);
            jdbc.update(orgSql, userId, eventId, price);
        }
        redirect.addFlashAttribute("message", "Мероприятие создано. Сеансов: " + sessions.size());
        return "redirect:/organizer/events";
    }

    @PostMapping("/events/reschedule")
    public String reschedule(@RequestParam Integer eventId, @RequestParam String startDate, @RequestParam String endDate,
                             HttpSession session, RedirectAttributes redirect) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";
        if (!Integer.valueOf(2).equals(session.getAttribute("roleId"))) return "redirect:/";
        try {
            LocalDateTime start = LocalDateTime.parse(startDate), end = LocalDateTime.parse(endDate);
            if (!end.isAfter(start)) throw new IllegalArgumentException();
            String sql = "UPDATE EVENTS SET EVENT_DATE = ?, EVENT_END_DATE = ? WHERE ID = ? AND CANCELLED = 0 " +
                    "AND EXISTS (SELECT 1 FROM ORGANIZER_EVENTS WHERE EVENT_ID = ? AND ORGANIZER_ID = ?)";
            int changed = jdbc.update(sql, Timestamp.valueOf(start), Timestamp.valueOf(end), eventId, eventId, userId);
            if (changed == 0) redirect.addFlashAttribute("error", "Мероприятие не найдено.");
            else redirect.addFlashAttribute("message", "Расписание изменено.");
        } catch (DateTimeException | IllegalArgumentException e) {
            redirect.addFlashAttribute("error", "Проверьте дату и время.");
        }
        return "redirect:/organizer/events";
    }

    // Добавление площадки
    @Transactional
    @PostMapping("/venues/add")
    public String addVenue(@RequestParam String name, @RequestParam String city, @RequestParam String address,
                           HttpSession session, RedirectAttributes redirect) {
        if (session.getAttribute("userId") == null) return "redirect:/login";
        if (!Integer.valueOf(2).equals(session.getAttribute("roleId"))) return "redirect:/";
        if (name.isBlank() || name.length() > 100 || city.length() > 100 || address.length() > 255) {
            redirect.addFlashAttribute("error", "Проверьте название и адрес площадки.");
            return "redirect:/organizer/events";
        }
        Integer venueId;
        do {
            venueId = jdbc.queryForObject("SELECT GEN_ID(GEN_VENUES_ID, 1) FROM RDB$DATABASE", Integer.class);
        } while (jdbc.queryForObject("SELECT COUNT(*) FROM VENUES WHERE ID = ?", Integer.class, venueId) > 0);
        jdbc.update("INSERT INTO VENUES (ID, NAME, CITY, ADDRESS) VALUES (?, ?, ?, ?)", venueId, name.trim(), city.trim(), address.trim());
        redirect.addFlashAttribute("message", "Площадка добавлена.");
        return "redirect:/organizer/events";
    }

    // 8-11. Просмотр заказов и изменение статусов
    @GetMapping("/orders")
    public String organizerOrders(HttpSession session, Model model) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";

        if (!Integer.valueOf(2).equals(session.getAttribute("roleId"))) return "redirect:/";

        String sql = "SELECT o.ID, o.CREATED_AT, s.NAME AS STATUS, o.STATUS_ID, ps.NAME AS PAYMENT, SUM(oi.QUANTITY) AS TICKETS, SUM(oi.PRICE * oi.QUANTITY) AS TOTAL_PRICE " +
                "FROM ORDERS o " +
                "JOIN ORDER_ITEMS oi ON o.ID = oi.ORDER_ID " +
                "JOIN ORGANIZER_EVENTS oe ON oi.EVENT_ID = oe.EVENT_ID " +
                "JOIN ORDER_STATUSES s ON o.STATUS_ID = s.ID JOIN PAYMENT_STATUSES ps ON ps.ID = o.PAYMENT_STATUS_ID " +
                "WHERE oe.ORGANIZER_ID = ? GROUP BY o.ID, o.CREATED_AT, s.NAME, o.STATUS_ID, ps.NAME ORDER BY o.CREATED_AT DESC";
        model.addAttribute("orders", jdbc.queryForList(sql, userId));
        model.addAttribute("revenue", jdbc.queryForObject("SELECT COALESCE(SUM(oi.PRICE * oi.QUANTITY), 0) FROM ORDER_ITEMS oi JOIN ORDERS o ON o.ID = oi.ORDER_ID JOIN ORGANIZER_EVENTS oe ON oe.EVENT_ID = oi.EVENT_ID WHERE oe.ORGANIZER_ID = ? AND o.PAYMENT_STATUS_ID = 2 AND o.STATUS_ID <> 3", BigDecimal.class, userId));
        return "organizer/orders";
    }

    @Transactional
    @PostMapping("/events/cancel")
    public String cancel(@RequestParam Integer eventId, HttpSession session, RedirectAttributes redirect) {
        if (!Integer.valueOf(2).equals(session.getAttribute("roleId"))) return "redirect:/login";
        Integer userId = (Integer) session.getAttribute("userId");
        int changed = jdbc.update("UPDATE EVENTS SET CANCELLED = 1 WHERE ID = ? AND EXISTS (SELECT 1 FROM ORGANIZER_EVENTS WHERE EVENT_ID = ? AND ORGANIZER_ID = ?)", eventId, eventId, userId);
        if (changed > 0) {
            jdbc.update("DELETE FROM CART_ITEMS WHERE EVENT_ID = ?", eventId);
            redirect.addFlashAttribute("message", "Сеанс отменён. Заказы сохранены для возврата.");
        }
        return "redirect:/organizer/events";
    }

    @Transactional
    @PostMapping("/events/edit")
    public String edit(@RequestParam Integer eventId, @RequestParam String title, @RequestParam String description,
                       @RequestParam BigDecimal price, HttpSession session) {
        if (!Integer.valueOf(2).equals(session.getAttribute("roleId"))) return "redirect:/login";
        Integer userId = (Integer) session.getAttribute("userId");
        if (title.isBlank() || title.length() > 150 || description.length() > 2000 || price.signum() < 0 || price.scale() > 2 || price.compareTo(new BigDecimal("99999999.99")) > 0) return "redirect:/organizer/events";
        int changed = jdbc.update("UPDATE EVENTS SET TITLE = ?, DESCRIPTION = ? WHERE ID = ? AND CANCELLED = 0 AND EXISTS (SELECT 1 FROM ORGANIZER_EVENTS WHERE EVENT_ID = ? AND ORGANIZER_ID = ?)", title, description, eventId, eventId, userId);
        if (changed > 0) jdbc.update("UPDATE ORGANIZER_EVENTS SET PRICE = ? WHERE EVENT_ID = ? AND ORGANIZER_ID = ?", price, eventId, userId);
        return "redirect:/organizer/events";
    }


    @Transactional
    @PostMapping("/halls/add")
    public String addHall(@RequestParam Integer venueId, @RequestParam String name, @RequestParam Integer rows,
                          @RequestParam Integer seats, HttpSession session, RedirectAttributes redirect) {
        if (!Integer.valueOf(2).equals(session.getAttribute("roleId"))) return "redirect:/login";
        if (rows < 1 || rows > 30 || seats < 1 || seats > 40 || name.isBlank() || name.length() > 100) {
            redirect.addFlashAttribute("error", "Проверьте название, количество рядов и мест.");
            return "redirect:/organizer/events";
        }
        Integer hallId = jdbc.queryForObject("SELECT GEN_ID(GEN_HALLS_ID, 1) FROM RDB$DATABASE", Integer.class);
        jdbc.update("INSERT INTO HALLS (ID, VENUE_ID, NAME, NUM_ROWS, NUM_SEATS) VALUES (?, ?, ?, ?, ?)", hallId, venueId, name, rows, seats);
        for (int r = 1; r <= rows; r++) for (int n = 1; n <= seats; n++)
            jdbc.update("INSERT INTO SEATS (HALL_ID, NUM_ROW, NUM_SEAT) VALUES (?, ?, ?)", hallId, r, n);
        return "redirect:/organizer/events";
    }

    @Transactional
    @PostMapping("/events/delete")
    public String delete(@RequestParam Integer eventId, HttpSession session, RedirectAttributes redirect) {
        if (!Integer.valueOf(2).equals(session.getAttribute("roleId"))) return "redirect:/login";
        Integer userId = (Integer) session.getAttribute("userId");
        var events = jdbc.queryForList("SELECT ID FROM EVENTS WHERE ID = ? WITH LOCK", eventId);
        if (events.isEmpty() || jdbc.queryForObject("SELECT COUNT(*) FROM ORGANIZER_EVENTS WHERE EVENT_ID = ? AND ORGANIZER_ID = ?", Integer.class, eventId, userId) == 0) return "redirect:/organizer/events";
        if (jdbc.queryForObject("SELECT COUNT(*) FROM ORDER_ITEMS WHERE EVENT_ID = ?", Integer.class, eventId) > 0) {
            redirect.addFlashAttribute("error", "Есть заказы. Отмените сеанс вместо удаления.");
        } else {
            jdbc.update("DELETE FROM CART_ITEMS WHERE EVENT_ID = ?", eventId);
            jdbc.update("DELETE FROM FAVORITES WHERE EVENT_ID = ?", eventId);
            jdbc.update("DELETE FROM ORGANIZER_EVENTS WHERE EVENT_ID = ?", eventId);
            jdbc.update("DELETE FROM EVENTS WHERE ID = ?", eventId);
        }
        return "redirect:/organizer/events";
    }


    @PostMapping("/orders/complete")
    public String completeOrder(@RequestParam Integer orderId, HttpSession session, RedirectAttributes redirect) {
        if (!Integer.valueOf(2).equals(session.getAttribute("roleId"))) return "redirect:/login";
        Integer userId = (Integer) session.getAttribute("userId");
        String sql = "UPDATE ORDERS SET STATUS_ID = 4 WHERE ID = ? AND STATUS_ID = 2 AND PAYMENT_STATUS_ID = 2 " +
                "AND EXISTS (SELECT 1 FROM ORDER_ITEMS oi WHERE oi.ORDER_ID = ?) " +
                "AND NOT EXISTS (SELECT 1 FROM ORDER_ITEMS oi WHERE oi.ORDER_ID = ? AND NOT EXISTS " +
                "(SELECT 1 FROM ORGANIZER_EVENTS oe WHERE oe.EVENT_ID = oi.EVENT_ID AND oe.ORGANIZER_ID = ?)) " +
                "AND NOT EXISTS (SELECT 1 FROM ORDER_ITEMS oi JOIN EVENTS e ON e.ID = oi.EVENT_ID WHERE oi.ORDER_ID = ? AND e.CANCELLED <> 0)";
        if (jdbc.update(sql, orderId, orderId, orderId, userId, orderId) == 0) redirect.addFlashAttribute("error", "Заказ недоступен для завершения. Смешанные заказы обрабатывает администратор.");
        return "redirect:/organizer/orders";
    }

}
