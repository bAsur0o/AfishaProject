package org.example;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.transaction.annotation.Transactional;
import jakarta.servlet.http.HttpSession;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.DateTimeException;

@Controller
@RequestMapping("/admin")
public class AdminController {

    @Autowired
    private JdbcTemplate jdbc;

    // 2. Управление пользователями
    @GetMapping("/users")
    public String users(Model model, HttpSession session) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        model.addAttribute("users", jdbc.queryForList("SELECT u.ID, u.LOGIN, u.EMAIL, u.FIRST_NAME, u.LAST_NAME, u.ROLE_ID, r.NAME as ROLE_NAME FROM USERS u JOIN ROLES r ON u.ROLE_ID = r.ID"));
        return "admin/users";
    }

    @PostMapping("/users/role")
    public String changeUserRole(@RequestParam Integer userId, @RequestParam Integer roleId, HttpSession session) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        jdbc.update("UPDATE USERS SET ROLE_ID = ? WHERE ID = ?", roleId, userId);
        return "redirect:/admin/users";
    }

    // 3. Модерация мероприятий
    @GetMapping("/events")
    public String events(@RequestParam(defaultValue = "false") boolean archive, Model model, HttpSession session) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        String sql = MainController.EVENT_SQL + " WHERE " + (archive ?
                "(COALESCE(e.EVENT_END_DATE, e.EVENT_DATE) IS NULL OR NOT (" + MainController.ACTIVE_TIME + "))" : MainController.ACTIVE_TIME);
        model.addAttribute("events", MainController.groupEvents(jdbc.queryForList(sql + " ORDER BY e.EVENT_DATE, e.ID")));
        model.addAttribute("archive", archive);
        model.addAttribute("categories", jdbc.queryForList("SELECT ID, NAME FROM CATEGORIES ORDER BY NAME"));
        model.addAttribute("venues", jdbc.queryForList("SELECT ID, NAME FROM VENUES ORDER BY NAME"));
        return "admin/events";
    }

    @PostMapping("/events/update")
    public String updateEvent(@RequestParam Integer eventId, @RequestParam String title, @RequestParam String description,
                              @RequestParam Integer categoryId, @RequestParam Integer venueId, @RequestParam String imageUrl,
                              @RequestParam String startDate, @RequestParam String endDate, HttpSession session, RedirectAttributes redirect) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        try {
            LocalDateTime start = LocalDateTime.parse(startDate), end = LocalDateTime.parse(endDate);
            if (!end.isAfter(start) || title.isBlank() || title.length() > 150 || description.length() > 2000 || imageUrl.length() > 255)
                throw new IllegalArgumentException();
            if (jdbc.queryForObject("SELECT COUNT(*) FROM CATEGORIES WHERE ID = ?", Integer.class, categoryId) == 0 ||
                    jdbc.queryForObject("SELECT COUNT(*) FROM VENUES WHERE ID = ?", Integer.class, venueId) == 0)
                throw new IllegalArgumentException();
            if (jdbc.queryForObject("SELECT COUNT(*) FROM EVENTS e JOIN HALLS h ON e.HALL_ID = h.ID WHERE e.ID = ? AND h.VENUE_ID <> ?", Integer.class, eventId, venueId) > 0) throw new IllegalArgumentException();
            String sql = "UPDATE EVENTS SET TITLE = ?, DESCRIPTION = ?, CATEGORY_ID = ?, VENUE_ID = ?, IMAGE_URL = ?, EVENT_DATE = ?, EVENT_END_DATE = ? WHERE ID = ?";
            int changed = jdbc.update(sql, title.trim(), description, categoryId, venueId, imageUrl, Timestamp.valueOf(start), Timestamp.valueOf(end), eventId);
            if (changed == 0) redirect.addFlashAttribute("error", "Мероприятие не найдено.");
            else redirect.addFlashAttribute("message", "Мероприятие изменено.");
        } catch (DateTimeException | IllegalArgumentException e) {
            redirect.addFlashAttribute("error", "Проверьте поля и расписание мероприятия.");
        }
        return "redirect:/admin/events";
    }

    @Transactional
    @PostMapping("/events/delete")
    public String deleteEvent(@RequestParam Integer eventId, HttpSession session, RedirectAttributes redirect) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        if (jdbc.queryForList("SELECT ID FROM EVENTS WHERE ID = ? WITH LOCK", eventId).isEmpty()) return "redirect:/admin/events";
        if (jdbc.queryForObject("SELECT COUNT(*) FROM ORDER_ITEMS WHERE EVENT_ID = ?", Integer.class, eventId) > 0) {
            redirect.addFlashAttribute("error", "Нельзя удалить мероприятие, на которое уже есть заказы.");
            return "redirect:/admin/events";
        }
        jdbc.update("DELETE FROM CART_ITEMS WHERE EVENT_ID = ?", eventId);
        jdbc.update("DELETE FROM FAVORITES WHERE EVENT_ID = ?", eventId);
        jdbc.update("DELETE FROM ORGANIZER_EVENTS WHERE EVENT_ID = ?", eventId);
        jdbc.update("DELETE FROM EVENTS WHERE ID = ?", eventId);
        return "redirect:/admin/events";
    }

    // 4. Управление категориями
    @GetMapping("/categories")
    public String categories(Model model, HttpSession session) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        model.addAttribute("categories", jdbc.queryForList("SELECT ID, NAME, CAST(SUBSTRING(DESCRIPTION FROM 1 FOR 2000) AS VARCHAR(2000)) AS DESCRIPTION FROM CATEGORIES"));
        return "admin/categories";
    }

    @PostMapping("/categories/add")
    public String addCategory(@RequestParam String name, @RequestParam String description, HttpSession session) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        jdbc.update("INSERT INTO CATEGORIES (NAME, DESCRIPTION) VALUES (?, ?)", name, description);
        return "redirect:/admin/categories";
    }

    // 5. Просмотр всех заказов
    @GetMapping("/orders")
    public String orders(Model model, HttpSession session) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        String sql = "SELECT o.*, u.LOGIN, s.NAME AS STATUS, p.NAME AS PAYMENT FROM ORDERS o JOIN USERS u ON o.USER_ID = u.ID JOIN ORDER_STATUSES s ON s.ID = o.STATUS_ID JOIN PAYMENT_STATUSES p ON p.ID = o.PAYMENT_STATUS_ID ORDER BY o.CREATED_AT DESC";
        model.addAttribute("orders", jdbc.queryForList(sql));
        return "admin/orders";
    }

    @PostMapping("/categories/update")
    public String updateCategory(@RequestParam Integer id, @RequestParam String name, @RequestParam String description, HttpSession session) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        jdbc.update("UPDATE CATEGORIES SET NAME = ?, DESCRIPTION = ? WHERE ID = ?", name, description, id);
        return "redirect:/admin/categories";
    }

    @PostMapping("/categories/delete")
    public String deleteCategory(@RequestParam Integer id, HttpSession session, RedirectAttributes redirect) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        if (jdbc.queryForObject("SELECT COUNT(*) FROM EVENTS WHERE CATEGORY_ID = ?", Integer.class, id) > 0) redirect.addFlashAttribute("error", "Категория используется.");
        else jdbc.update("DELETE FROM CATEGORIES WHERE ID = ?", id);
        return "redirect:/admin/categories";
    }

    @GetMapping("/venues")
    public String venues(HttpSession session, Model model) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        model.addAttribute("venues", jdbc.queryForList("SELECT * FROM VENUES ORDER BY NAME"));
        model.addAttribute("halls", jdbc.queryForList("SELECT h.*, v.NAME AS VENUE_NAME FROM HALLS h JOIN VENUES v ON v.ID = h.VENUE_ID ORDER BY v.NAME, h.NAME"));
        return "admin/venues";
    }

    @PostMapping("/venues/save")
    public String saveVenue(@RequestParam(required = false) Integer id, @RequestParam String name, @RequestParam String city, @RequestParam String address, HttpSession session) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        if (id == null) {
            do { id = jdbc.queryForObject("SELECT GEN_ID(GEN_VENUES_ID, 1) FROM RDB$DATABASE", Integer.class); }
            while (jdbc.queryForObject("SELECT COUNT(*) FROM VENUES WHERE ID = ?", Integer.class, id) > 0);
            jdbc.update("INSERT INTO VENUES (ID, NAME, CITY, ADDRESS) VALUES (?, ?, ?, ?)", id, name, city, address);
        } else jdbc.update("UPDATE VENUES SET NAME = ?, CITY = ?, ADDRESS = ? WHERE ID = ?", name, city, address, id);
        return "redirect:/admin/venues";
    }

    @Transactional
    @PostMapping("/halls/add")
    public String addHall(@RequestParam Integer venueId, @RequestParam String name, @RequestParam Integer rows,
                          @RequestParam Integer seats, @RequestParam java.math.BigDecimal price, HttpSession session, RedirectAttributes redirect) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        if (rows < 1 || rows > 30 || seats < 1 || seats > 40 || price.signum() < 0 || price.scale() > 2 || price.compareTo(new java.math.BigDecimal("99999999.99")) > 0) {
            redirect.addFlashAttribute("error", "Допустимо до 30 рядов и 40 мест, цена неотрицательная.");
            return "redirect:/admin/venues";
        }
        Integer id = jdbc.queryForObject("SELECT GEN_ID(GEN_HALLS_ID, 1) FROM RDB$DATABASE", Integer.class);
        jdbc.update("INSERT INTO HALLS (ID, VENUE_ID, NAME, NUM_ROWS, NUM_SEATS) VALUES (?, ?, ?, ?, ?)", id, venueId, name, rows, seats);
        for (int r = 1; r <= rows; r++) for (int n = 1; n <= seats; n++)
            jdbc.update("INSERT INTO SEATS (HALL_ID, NUM_ROW, NUM_SEAT, PRICE) VALUES (?, ?, ?, ?)", id, r, n, price);
        return "redirect:/admin/venues";
    }

    @PostMapping("/halls/price")
    public String hallPrice(@RequestParam Integer hallId, @RequestParam java.math.BigDecimal price, HttpSession session) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        if (price.signum() >= 0 && price.scale() <= 2 && price.compareTo(new java.math.BigDecimal("99999999.99")) <= 0) jdbc.update("UPDATE SEATS SET PRICE = ? WHERE HALL_ID = ?", price, hallId);
        return "redirect:/admin/venues";
    }

    @Transactional
    @PostMapping("/halls/delete")
    public String deleteHall(@RequestParam Integer hallId, HttpSession session, RedirectAttributes redirect) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        if (jdbc.queryForObject("SELECT COUNT(*) FROM EVENTS WHERE HALL_ID = ?", Integer.class, hallId) > 0 || jdbc.queryForObject("SELECT COUNT(*) FROM ORDER_ITEMS oi JOIN SEATS s ON s.ID = oi.SEAT_ID WHERE s.HALL_ID = ?", Integer.class, hallId) > 0 || jdbc.queryForObject("SELECT COUNT(*) FROM CART_ITEMS ci JOIN SEATS s ON s.ID = ci.SEAT_ID WHERE s.HALL_ID = ?", Integer.class, hallId) > 0) redirect.addFlashAttribute("error", "Зал используется.");
        else { jdbc.update("DELETE FROM SEATS WHERE HALL_ID = ?", hallId); jdbc.update("DELETE FROM HALLS WHERE ID = ?", hallId); }
        return "redirect:/admin/venues";
    }

    @PostMapping("/venues/delete")
    public String deleteVenue(@RequestParam Integer id, HttpSession session, RedirectAttributes redirect) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        if (jdbc.queryForObject("SELECT COUNT(*) FROM EVENTS WHERE VENUE_ID = ?", Integer.class, id) > 0 || jdbc.queryForObject("SELECT COUNT(*) FROM HALLS WHERE VENUE_ID = ?", Integer.class, id) > 0) redirect.addFlashAttribute("error", "Площадка используется.");
        else jdbc.update("DELETE FROM VENUES WHERE ID = ?", id);
        return "redirect:/admin/venues";
    }

    @PostMapping("/orders/status")
    public String orderStatus(@RequestParam Integer orderId, @RequestParam String action, HttpSession session) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        if ("complete".equals(action)) jdbc.update("UPDATE ORDERS SET STATUS_ID = 4 WHERE ID = ? AND STATUS_ID = 2 AND PAYMENT_STATUS_ID = 2 AND NOT EXISTS (SELECT 1 FROM ORDER_ITEMS oi JOIN EVENTS e ON e.ID = oi.EVENT_ID WHERE oi.ORDER_ID = ? AND e.CANCELLED <> 0)", orderId, orderId);
        if ("cancel".equals(action)) jdbc.update("UPDATE ORDERS SET STATUS_ID = 3 WHERE ID = ? AND STATUS_ID IN (1, 2)", orderId);
        if ("refund".equals(action)) jdbc.update("UPDATE ORDERS SET PAYMENT_STATUS_ID = 3 WHERE ID = ? AND STATUS_ID = 3 AND PAYMENT_STATUS_ID = 2", orderId);
        return "redirect:/admin/orders";
    }

    @GetMapping("/reports")
    public String reports(HttpSession session, Model model) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        model.addAttribute("rows", jdbc.queryForList("SELECT e.ID, e.TITLE, e.EVENT_DATE, SUM(oi.QUANTITY) AS TICKETS, SUM(oi.QUANTITY * oi.PRICE) AS REVENUE FROM EVENTS e JOIN ORDER_ITEMS oi ON oi.EVENT_ID = e.ID JOIN ORDERS o ON o.ID = oi.ORDER_ID WHERE o.STATUS_ID <> 3 AND o.PAYMENT_STATUS_ID = 2 GROUP BY e.ID, e.TITLE, e.EVENT_DATE ORDER BY e.EVENT_DATE"));
        return "admin/reports";
    }


    @PostMapping("/users/update")
    public String updateUser(@RequestParam Integer userId, @RequestParam String login, @RequestParam String email, @RequestParam String firstName, @RequestParam String lastName, HttpSession session) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        if (!login.isBlank() && jdbc.queryForObject("SELECT COUNT(*) FROM USERS WHERE LOGIN = ? AND ID <> ?", Integer.class, login, userId) == 0)
            jdbc.update("UPDATE USERS SET LOGIN = ?, EMAIL = ?, FIRST_NAME = ?, LAST_NAME = ? WHERE ID = ?", login, email, firstName, lastName, userId);
        return "redirect:/admin/users";
    }

    @PostMapping("/halls/rename")
    public String renameHall(@RequestParam Integer hallId, @RequestParam String name, HttpSession session) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        if (!name.isBlank() && name.length() <= 100) jdbc.update("UPDATE HALLS SET NAME = ? WHERE ID = ?", name, hallId);
        return "redirect:/admin/venues";
    }


    @Transactional
    @PostMapping("/events/cancel")
    public String cancelEvent(@RequestParam Integer eventId, HttpSession session) {
        if (!Integer.valueOf(3).equals(session.getAttribute("roleId"))) return "redirect:/login";
        jdbc.update("UPDATE EVENTS SET CANCELLED = 1 WHERE ID = ?", eventId);
        jdbc.update("DELETE FROM CART_ITEMS WHERE EVENT_ID = ?", eventId);
        return "redirect:/admin/events";
    }

}
