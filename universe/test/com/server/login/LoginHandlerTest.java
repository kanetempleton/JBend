package com.server.login;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.testkit.JBendExtension;
import com.testkit.TestKit;

/** Everything the login handler decides on its own, before or without the database. */
@ExtendWith(JBendExtension.class)
class LoginHandlerTest {

    private final LoginHandler lh = new LoginHandler();

    /** Run an operation whose callback fires straight away, and return the result. */
    private static LoginHandler.Result now(java.util.function.Consumer<LoginHandler.Callback> op) {
        List<LoginHandler.Result> out = new ArrayList<>();
        op.accept(out::add);
        assertEquals(1, out.size(), "the callback ran immediately, without the database");
        return out.get(0);
    }

    @Test
    void hashesAreSaltedPbkdf2() {
        String a = lh.hash("correct horse");
        String b = lh.hash("correct horse");
        assertTrue(a.startsWith("pbkdf2$120000$"), a);
        assertEquals(4, a.split("\\$").length);
        assertNotEquals(a, b, "a fresh salt every time");
        assertTrue(LoginHandler.matches("correct horse", a));
        assertTrue(LoginHandler.matches("correct horse", b));
        assertFalse(LoginHandler.matches("correct horse!", a));
        assertFalse(LoginHandler.matches("", a));
    }

    @Test
    void matchesUsesTheIterationCountStoredWithTheHash() {
        // a hash made with 1000 iterations elsewhere still verifies
        String full = lh.hash("pw");
        String[] p = full.split("\\$");
        assertFalse(LoginHandler.matches("pw", "pbkdf2$1000$" + p[2] + "$" + p[3]), "same salt and hash, wrong count: no match");
    }

    @Test
    void malformedStoredHashesNeverMatch() {
        assertFalse(LoginHandler.matches("pw", null));
        assertFalse(LoginHandler.matches(null, lh.hash("pw")));
        assertFalse(LoginHandler.matches("pw", "pw"), "a plain-text password in the table is not accepted");
        assertFalse(LoginHandler.matches("pw", "md5$1$a$b"));
        assertFalse(LoginHandler.matches("pw", "pbkdf2$abc$AAAA$AAAA"));
        assertFalse(LoginHandler.matches("pw", "pbkdf2$10$***$***"));
        assertFalse(LoginHandler.matches("pw", "pbkdf2$10$AAAA"));
    }

    @Test
    void unicodePasswords() {
        String h = lh.hash("pässwörd 🔑");
        assertTrue(LoginHandler.matches("pässwörd 🔑", h));
        assertFalse(LoginHandler.matches("passwort 🔑", h));
    }

    @Test
    void registrationRules() {
        assertEquals("bad-username", now(cb -> lh.register("ab", "secret1", "", "ip", cb)).code);
        assertEquals("bad-username", now(cb -> lh.register("a".repeat(21), "secret1", "", "ip", cb)).code);
        assertEquals("bad-username", now(cb -> lh.register("has space", "secret1", "", "ip", cb)).code);
        assertEquals("bad-username", now(cb -> lh.register("semi;colon", "secret1", "", "ip", cb)).code);
        assertEquals("bad-username", now(cb -> lh.register(null, "secret1", "", "ip", cb)).code);
        assertEquals("bad-password", now(cb -> lh.register("kane_t", "12345", "", "ip", cb)).code);
        assertEquals("bad-password", now(cb -> lh.register("kane_t", "x".repeat(73), "", "ip", cb)).code);
        assertEquals("bad-password", now(cb -> lh.register("kane_t", null, "", "ip", cb)).code);
        LoginHandler.Result r = now(cb -> lh.register("ab", "secret1", "", "ip", cb));
        assertFalse(r.ok);
        assertEquals("Usernames are 3 to 20 letters, digits or underscores.", r.message);
    }

    @Test
    void closedRegistration() {
        lh.setRegistrationOpen(false);
        LoginHandler.Result r = now(cb -> lh.register("kane_t", "secret1", "", "ip", cb));
        assertEquals("closed", r.code);
        assertEquals("Registration is closed.", r.message);
    }

    @Test
    void loginInputChecks() {
        assertEquals("invalid", now(cb -> lh.login(null, "pw", "ip", cb)).code);
        assertEquals("invalid", now(cb -> lh.login("u", null, "ip", cb)).code);
        assertEquals("invalid", now(cb -> lh.login("", "pw", "ip", cb)).code);
        assertEquals("invalid", now(cb -> lh.login("u".repeat(33), "pw", "ip", cb)).code);
        assertEquals("invalid", now(cb -> lh.verify("u", "p".repeat(73), "ip", cb)).code);
        assertEquals("Wrong username or password.", now(cb -> lh.login("", "", "ip", cb)).message);
    }

    @Test
    void bannedAccountsCannotLogIn() {
        lh.banUser("Griefer");
        assertEquals("banned", now(cb -> lh.login("GRIEFER", "whatever", "ip", cb)).code);
        assertEquals("banned", now(cb -> lh.verify("griefer", "whatever", "ip", cb)).code);
    }

    @Test
    void bans() {
        assertFalse(lh.userBanned(null));
        assertFalse(lh.ipBanned(null));
        lh.banUser("Bob");
        lh.banIP("10.1.1.1");
        assertTrue(lh.userBanned("BOB"));
        assertTrue(lh.ipBanned("10.1.1.1"));
        assertFalse(lh.ipBanned("10.1.1.2"));
        lh.bannedUsers().clear(); // a copy: changing it changes nothing
        assertTrue(lh.userBanned("bob"));
        lh.unbanUser("BOB");
        lh.unbanIP("10.1.1.1");
        assertFalse(lh.userBanned("bob"));
        assertFalse(lh.ipBanned("10.1.1.1"));
        lh.unbanUser("never-banned");
        lh.unbanIP("never-banned");
        assertTrue(JBendExtension.log().contains("No dataserver is configured; query dropped"), "without a database bans only last until restart");
    }

    @Test
    void unknownSessionTokens() {
        assertNull(lh.sessionUser(null));
        assertNull(lh.sessionUser("short"));
        assertNull(lh.sessionUser("0".repeat(64)));
        lh.logout(null);
        lh.logout("short");
        lh.logout("0".repeat(64));
        assertEquals(0, lh.sessionCount());
    }

    @Test
    void sessionLengthHasAFloor() {
        assertEquals(7 * 24 * 3600, lh.sessionSeconds());
        lh.setSessionSeconds(5);
        assertEquals(60, lh.sessionSeconds());
        lh.setSessionSeconds(3600);
        assertEquals(3600, lh.sessionSeconds());
    }

    @Test
    void resultJson() {
        LoginHandler.Result r = now(cb -> lh.register("ab", "secret1", "", "ip", cb));
        assertEquals("{\"ok\":false,\"code\":\"bad-username\",\"message\":\"Usernames are 3 to 20 letters, digits or underscores.\"}", r.toJSON());
        r.username = "a\"<b>";
        assertEquals("{\"ok\":false,\"code\":\"bad-username\",\"message\":\"Usernames are 3 to 20 letters, digits or underscores.\",\"user\":\"a\\\"\\u003cb\\u003e\"}", r.toJSON());
    }

    @Test
    void withoutADatabaseAccountsAreDisabled() {
        int before = com.Launcher.stage;
        lh.run();
        assertTrue(JBendExtension.log().contains("A login block needs a dataserver block before it"));
        assertTrue(com.Launcher.stage > before); // other threads may move it too
        lh.serverAction(null);
        TestKit.sleep(0);
    }
}
