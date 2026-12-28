package com.example.valueinsoftbackend.DatabaseRequests;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.User;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.List;

@Repository
public class DbUsers {

    private static final String USER_SELECT_COLUMNS =
            "id, \"userName\", \"userPassword\", \"userEmail\", \"firstName\", \"lastName\", " +
                    "\"userPhone\", \"userRole\", gender, \"branchId\", \"creationTime\", password_reset_required, credential_version";

    private static final String PUBLIC_USER_SELECT_COLUMNS =
            USER_SELECT_COLUMNS.replace("\"userPassword\", ", "");
    private static final RowMapper<User> userRowMapper = (rs, rowNum) -> { User user = new User(
            rs.getInt("id"),
            rs.getString("userName"),
            rs.getString("userPassword"),
            rs.getString("userEmail"),
            rs.getString("firstName"),
            rs.getString("lastName"),
            rs.getString("userPhone"),
            rs.getString("userRole"),
            rs.getInt("gender"),
            rs.getInt("branchId"),
            rs.getTimestamp("creationTime"),
            rs.getBoolean("password_reset_required")
    );
        user.setCredentialVersion(rs.getLong("credential_version"));
        return user;
    };

    private static final RowMapper<User> userDetailsRowMapper = (rs, rowNum) -> new User(
            rs.getInt("id"),
            rs.getString("userName"),
            null,
            rs.getString("userEmail"),
            rs.getString("firstName"),
            rs.getString("lastName"),
            rs.getString("userPhone"),
            rs.getString("userRole"),
            rs.getInt("gender"),
            rs.getInt("branchId"),
            rs.getTimestamp("creationTime"),
            rs.getBoolean("password_reset_required")
    );



    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;

    public DbUsers(JdbcTemplate jdbcTemplate, PasswordEncoder passwordEncoder) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
    }

    public boolean checkExistUsername(String userName) {
        String sql = "SELECT COUNT(*) FROM public.users WHERE lower(btrim(\"userName\")) = lower(btrim(?))";
        Integer count = jdbcTemplate.queryForObject(sql, Integer.class, userName);
        return count != null && count > 0;
    }

    public boolean checkExistingEmail(String email) {
        String sql = "SELECT COUNT(*) FROM public.users WHERE lower(btrim(\"userEmail\")) = lower(btrim(?))";
        Integer count = jdbcTemplate.queryForObject(sql, Integer.class, email);
        return count != null && count > 0;
    }

    public User getUser(String userName) {
        return getUserDetails(userName);
    }

    /** Credential-bearing lookup restricted to authentication and password verification. */
    public User getUserForAuthentication(String userName) {
        String sql = "SELECT " + USER_SELECT_COLUMNS + " FROM public.users WHERE \"userName\" = ?";
        List<User> users = jdbcTemplate.query(sql, userRowMapper, userName);
        return users.isEmpty() ? null : users.get(0);
    }

    /** Call within the onboarding transaction before checking or creating ownership. */
    public User getUserForUpdate(String userName) {
        String sql = "SELECT " + PUBLIC_USER_SELECT_COLUMNS + " FROM public.users WHERE \"userName\" = ? FOR UPDATE";
        List<User> users = jdbcTemplate.query(sql, userDetailsRowMapper, userName);
        return users.isEmpty() ? null : users.get(0);
    }

    public boolean hasActiveTenantAssignment(int userId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM public.tenant_role_assignments WHERE user_id = ? AND status = 'active'",
                Integer.class, userId);
        return count != null && count > 0;
    }
    public User getUserByUserNameOrEmail(String userNameOrEmail) {
        String sql = "SELECT " + PUBLIC_USER_SELECT_COLUMNS + " FROM public.users WHERE \"userName\" = ? OR \"userEmail\" = ? ORDER BY id ASC LIMIT 1";
        List<User> users = jdbcTemplate.query(sql, userDetailsRowMapper, userNameOrEmail, userNameOrEmail);
        return users.isEmpty() ? null : users.get(0);
    }

    public User getUserDetails(String userName) {
        String sql = "SELECT id, \"userName\", \"userEmail\", \"userRole\", \"userPhone\", \"branchId\", " +
                "\"firstName\", \"lastName\", gender, \"creationTime\", password_reset_required FROM public.users WHERE \"userName\" = ?";
        List<User> users = jdbcTemplate.query(sql, userDetailsRowMapper, userName);
        return users.isEmpty() ? null : users.get(0);
    }

    public List<User> getAllUsers(int branchId) {
        String sql = "SELECT " + PUBLIC_USER_SELECT_COLUMNS + " FROM public.users";
        if (branchId != 0) {
            sql += " WHERE \"branchId\" = ?";
            return jdbcTemplate.query(sql, userDetailsRowMapper, branchId);
        }
        return jdbcTemplate.query(sql, userDetailsRowMapper);
    }

    public List<User> getUsersForCompany(int companyId, Integer branchId) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        if (branchId != null && branchId > 0) {
            String sql = "SELECT " + PUBLIC_USER_SELECT_COLUMNS.replace("\"branchId\"", "u.\"branchId\"") +
                    " FROM public.users u JOIN public.\"Branch\" b ON b.\"branchId\" = u.\"branchId\"" +
                    " WHERE b.\"companyId\" = ? AND u.\"branchId\" = ?" +
                    " ORDER BY u.\"firstName\", u.\"lastName\", u.id";
            return jdbcTemplate.query(sql, userDetailsRowMapper, companyId, branchId);
        }

        String sql = "SELECT " + PUBLIC_USER_SELECT_COLUMNS.replace("\"branchId\"", "u.\"branchId\"") +
                " FROM public.users u WHERE" +
                " EXISTS (SELECT 1 FROM public.\"Branch\" b WHERE b.\"branchId\" = u.\"branchId\" AND b.\"companyId\" = ?)" +
                " OR EXISTS (SELECT 1 FROM public.\"Company\" c WHERE c.id = ? AND c.\"ownerId\" = u.id)" +
                " OR EXISTS (SELECT 1 FROM public.tenant_role_assignments tra" +
                "            WHERE tra.tenant_id = ? AND tra.user_id = u.id AND tra.status = 'active')" +
                " ORDER BY u.\"branchId\", u.\"firstName\", u.\"lastName\", u.id";
        return jdbcTemplate.query(sql, userDetailsRowMapper, companyId, companyId, companyId);
    }

    public List<User> searchUsersByName(String name, int branchId) {
        String sql = "SELECT " + PUBLIC_USER_SELECT_COLUMNS + " FROM public.users WHERE (\"firstName\" ILIKE ? OR \"lastName\" ILIKE ? OR \"userName\" ILIKE ?)";
        String query = "%" + name + "%";
        if (branchId != 0) {
            sql += " AND \"branchId\" = ?";
            return jdbcTemplate.query(sql, userDetailsRowMapper, query, query, query, branchId);
        }
        return jdbcTemplate.query(sql, userDetailsRowMapper, query, query, query);
    }

    public String getUserImg(String userName) {
        String sql = "SELECT \"imgFile\" FROM public.users WHERE \"userName\" = ?";
        List<String> images = jdbcTemplate.query(sql, (rs, rowNum) -> rs.getString("imgFile"), userName);
        return images.isEmpty() ? "" : images.get(0);
    }

    public String addUser(String username, String password, String email, String role, String fName, String lName,
                          int gender, String userPhone, int branchId, String imgFile) {
        if (checkExistUsername(username)) {
            throw new ApiException(HttpStatus.CONFLICT, "USER_EXISTS", "This username is already in use");
        }
        if (checkExistingEmail(email)) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_EXISTS", "This email is already in use");
        }

        String sql = "INSERT INTO public.users (\"userName\", \"userPassword\", \"userEmail\", \"userRole\", " +
                "\"userPhone\", \"branchId\", \"firstName\", \"lastName\", gender, \"creationTime\", \"imgFile\") " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        int rows = jdbcTemplate.update(
                sql,
                username,
                passwordEncoder.encode(password),
                email,
                role,
                userPhone,
                branchId,
                fName,
                lName,
                gender,
                new Timestamp(System.currentTimeMillis()),
                imgFile
        );
        return rows > 0 ? "The user added!" : "The user not added because of error!";
    }

    public String updateRole(String schemaName, int userId, String newRole) {
        TenantSqlIdentifiers.requirePositive(userId, "userId");
        String validatedSchemaName = TenantSqlIdentifiers.requireSchemaName(schemaName);
        String sql = "UPDATE " + validatedSchemaName + ".users SET \"userRole\" = ?" + ("public".equals(validatedSchemaName) ? ", credential_version = credential_version + 1" : "") + " WHERE id = ?";
        int rows = jdbcTemplate.update(sql, newRole, userId);
        return rows > 0 ? "The user Role Updated!" : "The user not Updated because of error!";
    }

    public void updateUserBranch(String userName, int branchId) {
        TenantSqlIdentifiers.requirePositive(branchId, "branchId");
        String sql = "UPDATE public.users SET \"branchId\" = ?, credential_version = credential_version + 1 WHERE \"userName\" = ?";
        int rows = jdbcTemplate.update(sql, branchId, userName);
        if (rows != 1) {
            throw new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User not found!");
        }
    }

    public String updateUserPassword(String userName, String oldPassword, String userPassword) {
        User user = getUserForAuthentication(userName);
        if (user == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User not found!");
        }
        if (!passwordEncoder.matches(oldPassword, user.getUserPassword())) {
            throw new ApiException(HttpStatus.CONFLICT, "PASSWORD_MISMATCH", "The Old Password incorrect!");
        }

        String sql = "UPDATE public.users SET \"userPassword\" = ?, password_reset_required = FALSE, credential_version = credential_version + 1 WHERE \"userName\" = ? AND credential_version = ? AND id = ?";
        int rows = jdbcTemplate.update(sql, passwordEncoder.encode(userPassword), userName, user.getCredentialVersion(), user.getUserId());
        if (rows != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CREDENTIALS_CHANGED", "Credentials changed; sign in again before retrying");
        }
        return "The Password Changed!";
    }

    public String adminResetUserPassword(String userName, int expectedBranchId, String userPassword, boolean passwordResetRequired) {
        User user = getUser(userName);
        if (user == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User not found!");
        }
        if (expectedBranchId > 0 && user.getBranchId() != expectedBranchId) {
            throw new ApiException(HttpStatus.FORBIDDEN, "USER_BRANCH_MISMATCH", "The selected user does not belong to this branch");
        }

        String sql = "UPDATE public.users SET \"userPassword\" = ?, password_reset_required = ?, credential_version = credential_version + 1 WHERE \"userName\" = ?";
        int rows = jdbcTemplate.update(sql, passwordEncoder.encode(userPassword), passwordResetRequired, userName);
        if (rows != 1) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "PASSWORD_UPDATE_FAILED", "The password could not be reset");
        }
        return passwordResetRequired ? "Password reset. User must change it on next login." : "Password reset.";
    }

    public String setPasswordResetRequired(String userName, boolean passwordResetRequired) {
        String sql = "UPDATE public.users SET password_reset_required = ?, credential_version = credential_version + 1 WHERE \"userName\" = ?";
        int rows = jdbcTemplate.update(sql, passwordResetRequired, userName);
        if (rows != 1) {
            throw new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User not found!");
        }
        return "Password reset requirement updated.";
    }

    public boolean isPasswordResetRequired(String userName) {
        String sql = "SELECT password_reset_required FROM public.users WHERE \"userName\" = ?";
        List<Boolean> values = jdbcTemplate.query(sql, (rs, rowNum) -> rs.getBoolean("password_reset_required"), userName);
        return !values.isEmpty() && Boolean.TRUE.equals(values.get(0));
    }

    public void upgradeStoredPassword(String userName, String oldEncodedPassword, long expectedVersion, String encodedPassword) throws DataAccessException {
        String sql = "UPDATE public.users SET \"userPassword\" = ?, credential_version = credential_version + 1 WHERE \"userName\" = ? AND \"userPassword\" = ? AND credential_version = ?";
        if (jdbcTemplate.update(sql, encodedPassword, userName, oldEncodedPassword, expectedVersion) != 1) {
            throw new org.springframework.security.authentication.BadCredentialsException("Credentials changed; sign in again");
        }
    }

    public String updateUserImg(String userName, String img) {
        String sql = "UPDATE public.users SET \"imgFile\" = ? WHERE \"userName\" = ?";
        int rows = jdbcTemplate.update(sql, img, userName);
        if (rows != 1) {
            throw new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User not found!");
        }
        return "The Image Updated!";
    }
}
