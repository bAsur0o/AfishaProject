package org.example;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import jakarta.servlet.http.HttpSession;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import java.math.BigDecimal;
import java.util.Map;
import java.util.List;
import java.util.HashSet;

@Controller
@RequestMapping("/customer")
public class CustomerController {

    @Autowired
    private JdbcTemplate jdbc;

    // 1-2. Профиль (Просмотр и редактирование)
    @GetMapping("/profile")
    public String profile(HttpSession session, Model model) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";

        String sql = "SELECT ID, LOGIN, EMAIL, FIRST_NAME, LAST_NAME FROM USERS WHERE ID = ?";
        Map<String, Object> userData = jdbc.queryForMap(sql, userId);
        model.addAttribute("user", userData);
        return "customer/profile";
    }

    @PostMapping("/profile/update")
    public String updateProfile(@RequestParam String firstName, @RequestParam String lastName,
                                @RequestParam String email, @RequestParam String login, HttpSession session) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";

        if (jdbc.queryForObject("SELECT COUNT(*) FROM USERS WHERE LOGIN = ? AND ID <> ?", Integer.class, login, userId) > 0) return "redirect:/customer/profile?duplicate";
        String sql = "UPDATE USERS SET FIRST_NAME = ?, LAST_NAME = ?, EMAIL = ?, LOGIN = ? WHERE ID = ?";
        jdbc.update(sql, firstName, lastName, email, login, userId);
        return "redirect:/customer/profile?success";
    }

    // 6. Избранное
    @GetMapping("/favorites")
    public String favorites(HttpSession session, Model model) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";

        // Избранное относится ко всему мероприятию, а не только к первому сеансу.
        var keys = new HashSet<List<Object>>();
        for (var event : favoriteEvents(userId)) keys.add(MainController.eventKey(event));
        var events = jdbc.queryForList(MainController.EVENT_SQL + " WHERE " + MainController.AVAILABLE + " ORDER BY e.EVENT_DATE, e.ID");
        events.removeIf(event -> !keys.contains(MainController.eventKey(event)));
        model.addAttribute("events", MainController.groupEvents(events));
        return "customer/favorites";
    }

    @PostMapping("/favorites/add")
    public String addFavorite(@RequestParam Integer eventId, HttpSession session) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";

        var events = jdbc.queryForList(MainController.EVENT_SQL + " WHERE e.ID = ? AND " + MainController.AVAILABLE, eventId);
        if (events.isEmpty()) return "redirect:/";
        var key = MainController.eventKey(events.get(0));
        for (var event : favoriteEvents(userId))
            if (MainController.eventKey(event).equals(key)) return "redirect:/";
        jdbc.update("INSERT INTO FAVORITES (USER_ID, EVENT_ID) VALUES (?, ?)", userId, eventId);
        return "redirect:/";
    }

    // 7-8. Корзина
    @Transactional
    @GetMapping("/cart")
    public String cart(HttpSession session, Model model) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";

        lockUser(userId);
        if (removeUnavailable(userId) > 0) model.addAttribute("expiredMessage", "Прошедшие или отменённые сеансы удалены из корзины.");
        String sql = "SELECT c.ID, e.TITLE, e.EVENT_DATE, e.EVENT_END_DATE, c.PRICE, " +
                "c.QUANTITY, c.SEAT_ID, s.NUM_ROW, s.NUM_SEAT, c.PRICE * c.QUANTITY AS SUBTOTAL " +
                "FROM CART_ITEMS c JOIN EVENTS e ON c.EVENT_ID = e.ID LEFT JOIN SEATS s ON s.ID = c.SEAT_ID WHERE c.USER_ID = ? ORDER BY c.ID";
        model.addAttribute("items", jdbc.queryForList(sql, userId));
        model.addAttribute("total", jdbc.queryForObject(
                "SELECT COALESCE(SUM(PRICE * QUANTITY), 0) FROM CART_ITEMS WHERE USER_ID = ?", BigDecimal.class, userId));
        model.addAttribute("paymentMethods", jdbc.queryForList("SELECT ID, NAME FROM PAYMENT_METHODS ORDER BY ID"));
        model.addAttribute("deliveryMethods", jdbc.queryForList("SELECT ID, NAME FROM DELIVERY_METHODS ORDER BY ID"));
        return "customer/cart";
    }

    @Transactional
    @PostMapping("/cart/add")
    public String addToCart(@RequestParam Integer eventId, @RequestParam(required = false) Integer seatId, HttpSession session, RedirectAttributes redirect) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";

        lockUser(userId);
        var event = jdbc.queryForList("SELECT ID, HALL_ID, CANCELLED FROM EVENTS WHERE ID = ? AND COALESCE(EVENT_END_DATE, EVENT_DATE) > CURRENT_TIMESTAMP WITH LOCK", eventId);
        if (event.isEmpty() || ((Number) event.get(0).get("CANCELLED")).intValue() != 0) {
            redirect.addFlashAttribute("error", "Этот сеанс уже закончился или отменён.");
            return "redirect:/";
        }
        Object hallId = event.get(0).get("HALL_ID");
        if (hallId != null && seatId == null) return "redirect:/event/" + eventId;
        if (seatId != null && (hallId == null || jdbc.queryForObject("SELECT COUNT(*) FROM SEATS WHERE ID = ? AND HALL_ID = ?", Integer.class, seatId, hallId) == 0)) return "redirect:/event/" + eventId;
        // Цена берётся из базы, а не из HTML.
        BigDecimal price = jdbc.queryForObject("SELECT MIN(PRICE) FROM ORGANIZER_EVENTS WHERE EVENT_ID = ? AND PRICE >= 0", BigDecimal.class, eventId);
        if (price == null) {
            redirect.addFlashAttribute("error", "На это мероприятие пока нет билетов.");
            return "redirect:/";
        }
        if (seatId != null) {
            if (sold(eventId, seatId) || jdbc.queryForObject("SELECT COUNT(*) FROM CART_ITEMS WHERE USER_ID = ? AND EVENT_ID = ? AND SEAT_ID = ?", Integer.class, userId, eventId, seatId) > 0) {
                redirect.addFlashAttribute("error", "Место уже занято или есть в корзине.");
                return "redirect:/event/" + eventId;
            }
            BigDecimal seatPrice = jdbc.queryForObject("SELECT PRICE FROM SEATS WHERE ID = ?", BigDecimal.class, seatId);
            jdbc.update("INSERT INTO CART_ITEMS (USER_ID, EVENT_ID, SEAT_ID, QUANTITY, PRICE) VALUES (?, ?, ?, 1, ?)", userId, eventId, seatId, seatPrice == null ? price : seatPrice);
            return "redirect:/customer/cart";
        }
        var rows = jdbc.queryForList("SELECT ID, QUANTITY FROM CART_ITEMS WHERE USER_ID = ? AND EVENT_ID = ? AND SEAT_ID IS NULL ORDER BY ID", userId, eventId);
        if (rows.isEmpty()) {
            jdbc.update("INSERT INTO CART_ITEMS (USER_ID, EVENT_ID, QUANTITY, PRICE) VALUES (?, ?, 1, ?)", userId, eventId, price);
        } else {
            Map<String, Object> row = rows.get(0);
            int quantity = row.get("QUANTITY") == null ? 1 : ((Number) row.get("QUANTITY")).intValue();
            if (quantity >= 99) {
                redirect.addFlashAttribute("error", "Не более 99 билетов в одной позиции.");
                return "redirect:/customer/cart";
            }
            jdbc.update("UPDATE CART_ITEMS SET QUANTITY = ?, PRICE = ? WHERE ID = ? AND USER_ID = ?", quantity + 1, price, row.get("ID"), userId);
        }
        return "redirect:/customer/cart";
    }

    @Transactional
    @PostMapping("/cart/quantity")
    public String changeQuantity(@RequestParam Integer cartItemId, @RequestParam Integer quantity,
                                 HttpSession session, RedirectAttributes redirect) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";
        if (quantity < 1 || quantity > 99) {
            redirect.addFlashAttribute("error", "Количество билетов должно быть от 1 до 99.");
            return "redirect:/customer/cart";
        }
        lockUser(userId);
        jdbc.update("UPDATE CART_ITEMS SET QUANTITY = ? WHERE ID = ? AND USER_ID = ? AND SEAT_ID IS NULL", quantity, cartItemId, userId);
        return "redirect:/customer/cart";
    }

    // 9-11. Оформление заказа
    @Transactional
    @PostMapping("/checkout")
    public String checkout(@RequestParam Integer paymentMethodId, @RequestParam Integer deliveryId,
                           HttpSession session, RedirectAttributes redirect) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";
        lockUser(userId);

        if (removeUnavailable(userId) > 0) {
            redirect.addFlashAttribute("error", "Прошедшие или отменённые сеансы удалены. Проверьте сумму корзины.");
            return "redirect:/customer/cart";
        }
        var items = jdbc.queryForList("SELECT EVENT_ID, SEAT_ID, QUANTITY FROM CART_ITEMS WHERE USER_ID = ? ORDER BY EVENT_ID, ID", userId);
        var selectedSeats = new HashSet<String>();
        for (var item : items) {
            Integer eventId = ((Number) item.get("EVENT_ID")).intValue();
            var eventRows = jdbc.queryForList("SELECT ID, HALL_ID, CANCELLED FROM EVENTS WHERE ID = ? AND COALESCE(EVENT_END_DATE, EVENT_DATE) > CURRENT_TIMESTAMP WITH LOCK", eventId);
            if (eventRows.isEmpty()) { redirect.addFlashAttribute("error", "Сеанс уже закончился или удалён."); return "redirect:/customer/cart"; }
            var event = eventRows.get(0);
            Integer seat = item.get("SEAT_ID") == null ? null : ((Number) item.get("SEAT_ID")).intValue();
            if (((Number) event.get("CANCELLED")).intValue() != 0 || (seat == null && event.get("HALL_ID") != null) || (seat != null && (!selectedSeats.add(eventId + ":" + seat) || ((Number) item.get("QUANTITY")).intValue() != 1 || sold(eventId, seat) || jdbc.queryForObject("SELECT COUNT(*) FROM SEATS WHERE ID = ? AND HALL_ID = ?", Integer.class, seat, event.get("HALL_ID")) == 0))) {
                redirect.addFlashAttribute("error", "Один из билетов недоступен. Удалите его из корзины.");
                return "redirect:/customer/cart";
            }
        }
        BigDecimal total = jdbc.queryForObject("SELECT SUM(PRICE * QUANTITY) FROM CART_ITEMS WHERE USER_ID = ?", BigDecimal.class, userId);
        if (total == null) {
            redirect.addFlashAttribute("error", "Корзина пуста.");
            return "redirect:/customer/cart";
        }
        if (total.signum() < 0 || total.compareTo(new BigDecimal("99999999.99")) > 0) {
            redirect.addFlashAttribute("error", "Сумма заказа недопустима. Проверьте корзину.");
            return "redirect:/customer/cart";
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM PAYMENT_METHODS WHERE ID = ?", Integer.class, paymentMethodId) == 0 ||
            jdbc.queryForObject("SELECT COUNT(*) FROM DELIVERY_METHODS WHERE ID = ?", Integer.class, deliveryId) == 0) {
            redirect.addFlashAttribute("error", "Выберите способ оплаты и получения.");
            return "redirect:/customer/cart";
        }

        // Используем существующий генератор Firebird, а не SELECT MAX(ID).
        Integer orderId;
        do { orderId = jdbc.queryForObject("SELECT GEN_ID(GEN_ORDERS_ID, 1) FROM RDB$DATABASE", Integer.class); }
        while (jdbc.queryForObject("SELECT COUNT(*) FROM ORDERS WHERE ID = ?", Integer.class, orderId) > 0);
        String orderSql = "INSERT INTO ORDERS (ID, USER_ID, TOTAL_PRICE, STATUS_ID, DELIVERY_ID, PAYMENT_METHOD_ID, PAYMENT_STATUS_ID) VALUES (?, ?, ?, 2, ?, ?, 2)";
        jdbc.update(orderSql, orderId, userId, total, deliveryId, paymentMethodId);
        String moveItems = "INSERT INTO ORDER_ITEMS (ORDER_ID, EVENT_ID, SEAT_ID, QUANTITY, PRICE) SELECT ?, EVENT_ID, SEAT_ID, QUANTITY, PRICE FROM CART_ITEMS WHERE USER_ID = ?";
        jdbc.update(moveItems, orderId, userId);
        jdbc.update("DELETE FROM CART_ITEMS WHERE USER_ID = ?", userId);
        return "redirect:/customer/orders";
    }

    private int removeUnavailable(Integer userId) {
        return jdbc.update("DELETE FROM CART_ITEMS WHERE USER_ID = ? AND EVENT_ID IN " +
                "(SELECT e.ID FROM EVENTS e WHERE e.CANCELLED <> 0 OR COALESCE(e.EVENT_END_DATE, e.EVENT_DATE) IS NULL OR NOT (" + MainController.ACTIVE_TIME + "))", userId);
    }

    // Защита от одновременного изменения корзины при оформлении заказа.
    private void lockUser(Integer userId) {
        jdbc.queryForObject("SELECT ID FROM USERS WHERE ID = ? WITH LOCK", Integer.class, userId);
    }

    // 12-14. История заказов
    @GetMapping("/orders")
    public String orders(HttpSession session, Model model) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";

        String sql = "SELECT o.ID, o.TOTAL_PRICE, o.CREATED_AT, s.NAME AS STATUS, d.NAME AS DELIVERY, p.NAME AS PAYMENT, o.STATUS_ID, o.PAYMENT_STATUS_ID " +
                "FROM ORDERS o " +
                "JOIN ORDER_STATUSES s ON o.STATUS_ID = s.ID " +
                "JOIN DELIVERY_METHODS d ON o.DELIVERY_ID = d.ID JOIN PAYMENT_STATUSES p ON p.ID = o.PAYMENT_STATUS_ID " +
                "WHERE o.USER_ID = ? ORDER BY o.CREATED_AT DESC";
        model.addAttribute("orders", jdbc.queryForList(sql, userId));
        return "customer/orders";
    }
    // Удаление из корзины
    @Transactional
    @PostMapping("/cart/remove")
    public String removeFromCart(@RequestParam Integer cartItemId, HttpSession session) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";

        lockUser(userId);
        // Удаляем только если это билет текущего пользователя
        jdbc.update("DELETE FROM CART_ITEMS WHERE ID = ? AND USER_ID = ?", cartItemId, userId);
        return "redirect:/customer/cart";
    }

    private boolean sold(Integer eventId, Integer seatId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ORDER_ITEMS oi JOIN ORDERS o ON o.ID = oi.ORDER_ID WHERE oi.EVENT_ID = ? AND oi.SEAT_ID = ? AND o.STATUS_ID <> 3", Integer.class, eventId, seatId) > 0;
    }

    @PostMapping("/favorites/remove")
    public String removeFavorite(@RequestParam Integer eventId, HttpSession session) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";
        var events = jdbc.queryForList(MainController.EVENT_SQL + " WHERE e.ID = ?", eventId);
        if (!events.isEmpty()) {
            var key = MainController.eventKey(events.get(0));
            for (var event : favoriteEvents(userId))
                if (MainController.eventKey(event).equals(key))
                    jdbc.update("DELETE FROM FAVORITES WHERE USER_ID = ? AND EVENT_ID = ?", userId, event.get("ID"));
        }
        return "redirect:/customer/favorites";
    }

    private List<Map<String, Object>> favoriteEvents(Integer userId) {
        return jdbc.queryForList(MainController.EVENT_SQL +
                " WHERE EXISTS (SELECT 1 FROM FAVORITES f WHERE f.EVENT_ID = e.ID AND f.USER_ID = ?)", userId);
    }

    @GetMapping("/orders/{id}")
    public String order(@PathVariable Integer id, HttpSession session, Model model) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";
        var orders = jdbc.queryForList("SELECT o.ID, o.TOTAL_PRICE, o.CREATED_AT, o.STATUS_ID, o.PAYMENT_STATUS_ID, s.NAME AS STATUS, p.NAME AS PAYMENT, d.NAME AS DELIVERY FROM ORDERS o JOIN ORDER_STATUSES s ON s.ID = o.STATUS_ID JOIN PAYMENT_STATUSES p ON p.ID = o.PAYMENT_STATUS_ID JOIN DELIVERY_METHODS d ON d.ID = o.DELIVERY_ID WHERE o.ID = ? AND o.USER_ID = ?", id, userId);
        if (orders.isEmpty()) return "redirect:/customer/orders";
        model.addAttribute("order", orders.get(0));
        model.addAttribute("items", jdbc.queryForList("SELECT oi.ID, oi.QUANTITY, oi.PRICE, e.TITLE, e.EVENT_DATE, e.EVENT_END_DATE, e.CANCELLED, v.NAME AS VENUE_NAME, h.NAME AS HALL_NAME, s.NUM_ROW, s.NUM_SEAT FROM ORDER_ITEMS oi JOIN EVENTS e ON e.ID = oi.EVENT_ID JOIN VENUES v ON v.ID = e.VENUE_ID LEFT JOIN HALLS h ON h.ID = e.HALL_ID LEFT JOIN SEATS s ON s.ID = oi.SEAT_ID WHERE oi.ORDER_ID = ?", id));
        return "customer/order";
    }

    @PostMapping("/orders/cancel")
    public String cancelOrder(@RequestParam Integer orderId, HttpSession session) {
        Integer userId = (Integer) session.getAttribute("userId");
        if (userId == null) return "redirect:/login";
        jdbc.update("UPDATE ORDERS SET STATUS_ID = 3 WHERE ID = ? AND USER_ID = ? AND STATUS_ID IN (1, 2)", orderId, userId);
        return "redirect:/customer/orders/" + orderId;
    }

}
