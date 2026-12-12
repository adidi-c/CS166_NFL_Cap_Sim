package core;

import dao.UserDao.UserRow;

// Who's logged in and what role they have. There are no passwords: you pick a user at startup.
// Only admins can change real data (sign, cut, trade, manage users). Everyone can look things up
// and build scenarios.
public final class Session {

    // the season the app treats as "now"
    public static final int CURRENT_SEASON = 2026;

    private static UserRow user;

    private Session() {}

    public static void start(UserRow u) {
        user = u;
    }

    public static UserRow user() {
        return user;
    }

    public static int userId() {
        return user.userId();
    }

    public static boolean isAdmin() {
        return user != null && "admin".equals(user.role());
    }
}
