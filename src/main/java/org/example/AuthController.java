package org.example;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import jakarta.servlet.http.HttpSession;
import java.util.Map;
import java.util.Base64;
import java.security.SecureRandom;
import java.security.MessageDigest;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

@Controller
public class AuthController {

    @Autowired
    private JdbcTemplate jdbc;

    // 1. Открытие страницы логина (GET)
    @GetMapping("/login")
    public String loginPage() {
        return "login";
    }

    // 2. Обработка входа (POST)
    @PostMapping("/login")
    public String login(@RequestParam String login, @RequestParam String password, HttpSession session, jakarta.servlet.http.HttpServletRequest request, RedirectAttributes redirect) {
        String sql = "SELECT ID, ROLE_ID, PASSWORD FROM USERS WHERE LOGIN = ?";
        try {
            Map<String, Object> user = jdbc.queryForMap(sql, login);
            String stored = (String) user.get("PASSWORD");
            if (!matches(password, stored)) throw new IllegalArgumentException();
            if (!stored.startsWith("pbkdf2$")) jdbc.update("UPDATE USERS SET PASSWORD = ? WHERE ID = ?", hash(password), user.get("ID"));
            session.invalidate();
            session = request.getSession();
            session.setAttribute("userId", user.get("ID"));
            session.setAttribute("roleId", user.get("ROLE_ID"));

            // Получаем роль и перенаправляем на нужную страницу
            int roleId = (int) user.get("ROLE_ID");
            if (roleId == 3) return "redirect:/admin/users";       // Админ
            if (roleId == 2) return "redirect:/organizer/events";  // Организатор
            return "redirect:/";                                   // Покупатель
        } catch (Exception e) {
            redirect.addFlashAttribute("error", "Неверный логин или пароль");
            return "redirect:/login";
        }
    }

    // 3. Регистрация (POST)
    @PostMapping("/register")
    public String register(@RequestParam String login, @RequestParam String password, @RequestParam String email, RedirectAttributes redirect) {
        try {
            // По умолчанию роль 1 (Покупатель)
            if (login.isBlank() || password.length() < 6 || jdbc.queryForObject("SELECT COUNT(*) FROM USERS WHERE LOGIN = ?", Integer.class, login) > 0) throw new IllegalArgumentException();
            jdbc.update("INSERT INTO USERS (LOGIN, PASSWORD, EMAIL, ROLE_ID) VALUES (?, ?, ?, 1)", login, hash(password), email);
            redirect.addFlashAttribute("message", "Регистрация успешна! Теперь войдите.");
        } catch (Exception e) {
            redirect.addFlashAttribute("error", "Ошибка: такой логин уже существует.");
        }
        return "redirect:/login";
    }

    // 4. Выход (GET)
    @GetMapping("/logout")
    public String logout(HttpSession session) {
        session.invalidate();
        return "redirect:/";
    }

    private byte[] key(String password, byte[] salt) {
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(password.toCharArray(), salt, 600000, 256)).getEncoded(); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private String hash(String password) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        return "pbkdf2$" + Base64.getEncoder().encodeToString(salt) + "$" + Base64.getEncoder().encodeToString(key(password, salt));
    }

    private boolean matches(String password, String stored) {
        if (!stored.startsWith("pbkdf2$")) return stored.equals(password);
        String[] parts = stored.split("\\$");
        return parts.length == 3 && MessageDigest.isEqual(Base64.getDecoder().decode(parts[2]), key(password, Base64.getDecoder().decode(parts[1])));
    }

}
