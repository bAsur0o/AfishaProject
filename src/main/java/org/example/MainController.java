package org.example;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Controller
public class MainController {
    @Autowired private JdbcTemplate jdbc;

    static final String EVENT_SQL = "SELECT e.ID, e.TITLE, e.IMAGE_URL, e.CATEGORY_ID, e.VENUE_ID, e.HALL_ID, e.CANCELLED, " +
            "CAST(SUBSTRING(e.DESCRIPTION FROM 1 FOR 2000) AS VARCHAR(2000)) AS DESCRIPTION, " +
            "e.EVENT_DATE, e.EVENT_END_DATE, c.NAME AS CATEGORY_NAME, v.NAME AS VENUE_NAME, v.CITY, v.ADDRESS, h.NAME AS HALL_NAME, p.PRICE, p.ORGANIZER_ID " +
            "FROM EVENTS e JOIN CATEGORIES c ON e.CATEGORY_ID = c.ID JOIN VENUES v ON e.VENUE_ID = v.ID " +
            "LEFT JOIN HALLS h ON h.ID = e.HALL_ID LEFT JOIN (SELECT EVENT_ID, MIN(PRICE) AS PRICE, MIN(ORGANIZER_ID) AS ORGANIZER_ID " +
            "FROM ORGANIZER_EVENTS GROUP BY EVENT_ID) p ON p.EVENT_ID = e.ID";
    static final String ACTIVE_TIME = "COALESCE(e.EVENT_END_DATE, e.EVENT_DATE) > CURRENT_TIMESTAMP";
    static final String AVAILABLE = "e.CANCELLED = 0 AND " + ACTIVE_TIME;

    // Одинаковые данные мероприятия объединяют сеансы, но ID билетов не меняются.
    static List<Object> eventKey(Map<String, Object> event) {
        return Arrays.asList(event.get("TITLE"), event.get("CATEGORY_ID"), event.get("VENUE_ID"),
                event.get("HALL_ID"), event.get("ORGANIZER_ID"), event.get("DESCRIPTION"), event.get("IMAGE_URL"));
    }

    static List<List<Map<String, Object>>> groupEvents(List<Map<String, Object>> events) {
        Map<List<Object>, List<Map<String, Object>>> groups = new LinkedHashMap<>();
        for (var event : events) {
            groups.computeIfAbsent(eventKey(event), key -> new ArrayList<>()).add(event);
        }
        return new ArrayList<>(groups.values());
    }

    @GetMapping("/")
    public String index(@RequestParam(required = false) String search, @RequestParam(required = false) Integer categoryId,
                        @RequestParam(required = false) String city, @RequestParam(required = false) String date, Model model) {
        String sql = EVENT_SQL + " WHERE " + AVAILABLE;
        List<Object> args = new ArrayList<>();
        if (search != null && !search.isBlank()) { sql += " AND e.TITLE CONTAINING ?"; args.add(search); }
        if (categoryId != null) { sql += " AND e.CATEGORY_ID = ?"; args.add(categoryId); }
        if (city != null && !city.isBlank()) { sql += " AND v.CITY CONTAINING ?"; args.add(city); }
        if (date != null && !date.isBlank()) { sql += " AND CAST(e.EVENT_DATE AS DATE) = CAST(? AS DATE)"; args.add(date); }
        model.addAttribute("events", groupEvents(jdbc.queryForList(sql + " ORDER BY e.EVENT_DATE, e.ID", args.toArray())));
        model.addAttribute("categories", jdbc.queryForList("SELECT ID, NAME FROM CATEGORIES ORDER BY NAME"));
        model.addAttribute("search", search);
        model.addAttribute("categoryId", categoryId);
        model.addAttribute("city", city);
        model.addAttribute("date", date);
        return "index";
    }

    @GetMapping({"/event/{id}", "/buy/{id}"})
    public String event(@PathVariable Integer id, @RequestParam(required = false) Integer sessionId, Model model) {
        var events = jdbc.queryForList(EVENT_SQL + " WHERE e.ID = ?", id);
        if (events.isEmpty()) return "redirect:/";
        var event = events.get(0);
        var key = eventKey(event);
        var sessions = jdbc.queryForList(EVENT_SQL + " WHERE " + AVAILABLE +
                " AND e.TITLE = ? AND e.CATEGORY_ID = ? AND e.VENUE_ID = ? ORDER BY e.EVENT_DATE, e.ID",
                event.get("TITLE"), event.get("CATEGORY_ID"), event.get("VENUE_ID"));
        sessions.removeIf(slot -> !eventKey(slot).equals(key));
        if (sessions.isEmpty()) return "redirect:/";

        // Выбранный сеанс должен относиться именно к этому мероприятию.
        int selectedId = sessionId == null ? id : sessionId;
        event = sessions.get(0);
        for (var slot : sessions) {
            if (((Number) slot.get("ID")).intValue() == selectedId) event = slot;
        }
        if (((Number) event.get("ID")).intValue() != selectedId)
            model.addAttribute("error", "Выбранный сеанс недоступен. Выберите другую дату.");
        model.addAttribute("event", event);
        model.addAttribute("sessions", sessions);
        String seats = "SELECT s.ID, s.NUM_ROW, s.NUM_SEAT, COALESCE(s.PRICE, (SELECT MIN(PRICE) FROM ORGANIZER_EVENTS WHERE EVENT_ID = e.ID)) AS PRICE, " +
                "CASE WHEN EXISTS (SELECT 1 FROM ORDER_ITEMS oi JOIN ORDERS o ON o.ID = oi.ORDER_ID WHERE oi.EVENT_ID = e.ID AND oi.SEAT_ID = s.ID AND o.STATUS_ID <> 3) THEN 1 ELSE 0 END AS TAKEN " +
                "FROM EVENTS e JOIN SEATS s ON s.HALL_ID = e.HALL_ID WHERE e.ID = ? ORDER BY s.NUM_ROW, s.NUM_SEAT";
        var rows = new LinkedHashMap<Integer, List<Map<String, Object>>>();
        for (var seat : jdbc.queryForList(seats, event.get("ID"))) {
            int row = ((Number) seat.get("NUM_ROW")).intValue();
            rows.computeIfAbsent(row, k -> new ArrayList<>()).add(seat);
        }
        model.addAttribute("seatRows", rows);
        return "event";
    }

    @GetMapping("/cart") public String cart() { return "redirect:/customer/cart"; }
    @GetMapping("/orders") public String orders() { return "redirect:/customer/orders"; }
}
