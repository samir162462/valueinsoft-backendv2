package com.example.valueinsoftbackend.DatabaseRequests;

import lombok.extern.slf4j.Slf4j;

import com.example.valueinsoftbackend.Model.Client;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

@Repository
@Slf4j
public class DbClient {

    private static final int MAX_LOOKUP_ROWS = 50;
    private static final int MAX_PLATFORM_DETAIL_ROWS = 1000;
    private final JdbcTemplate jdbcTemplate;

    public DbClient(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    private String checkExistClientName(int companyId, String phone) {
        try {
            String query = "SELECT \"clientName\", \"clientPhone\" FROM " + TenantSqlIdentifiers.clientTable(companyId) +
                    " WHERE \"clientPhone\" = ?";
            return jdbcTemplate.query(query, rs -> {
                if (rs.next()) {
                    return rs.getString(1) + " , Phone:" + rs.getString(2);
                }
                return null;
            }, phone);
        } catch (Exception e) {
            log.warn("Failed to check client uniqueness for company {}", companyId, e);
            return null;
        }
    }

    public int updateClientStatus(int companyId, int clientId, String status, String actorName) {
        String query = "UPDATE " + TenantSqlIdentifiers.clientTable(companyId) +
                " SET status = ?," +
                "     archived_at = CASE WHEN ? = 'ARCHIVED' THEN CURRENT_TIMESTAMP ELSE NULL END," +
                "     updated_by = ?," +
                "     updated_at = CURRENT_TIMESTAMP," +
                "     version = COALESCE(version, 0) + 1" +
                " WHERE c_id = ?";
        return jdbcTemplate.update(query, status, status, actorName, clientId);
    }

    public ResponseEntity<ArrayList<Client>> getClientByPhoneNumberOrName(int companyId, String phone, String name,
                                                                          Timestamp date, String shiftStartTime,
                                                                          List<Integer> branchIds) {
        return getClientByPhoneNumberOrName(
                companyId, phone, name, date, shiftStartTime, branchIds, MAX_LOOKUP_ROWS);
    }

    public ResponseEntity<ArrayList<Client>> getClientByPhoneNumberOrName(int companyId, String phone, String name,
                                                                          Timestamp date, String shiftStartTime,
                                                                          List<Integer> branchIds, int maxRows) {
        try {
            StringBuilder queryBuilder = new StringBuilder(
                    "SELECT c.c_id, c.\"clientName\", c.\"clientPhone\", c.gender, c.description, " +
                            "c.\"branchId\", b.\"branchName\", c.\"registeredTime\" FROM ")
                    .append(TenantSqlIdentifiers.clientTable(companyId))
                    .append(" c LEFT JOIN public.\"Branch\" b ON b.\"branchId\" = c.\"branchId\"")
                    .append(" WHERE ");
            List<Object> params = new ArrayList<>();

            appendBranchScope(queryBuilder, params, branchIds, true);

            if (name == null) {
                queryBuilder.append("c.\"clientPhone\" = ?");
                params.add(phone);
            } else {
                queryBuilder.append("c.\"clientName\" ILIKE ?");
                params.add("%" + name + "%");
            }

            queryBuilder.append(" ORDER BY c.c_id DESC LIMIT ?");
            params.add(Math.max(1, Math.min(maxRows, MAX_LOOKUP_ROWS)));

            List<Client> clients = jdbcTemplate.query(queryBuilder.toString(), params.toArray(), getClientRowMapper());
            return ResponseEntity.ok(new ArrayList<>(clients));
        } catch (Exception e) {
            log.error("Failed to fetch clients for company {} branches {}", companyId, branchIds, e);
            return ResponseEntity.noContent().build();
        }
    }

    public ResponseEntity<ArrayList<Client>> getClientByPhoneNumberOrName(int companyId, String phone, String name,
                                                                          Timestamp date, String shiftStartTime,
                                                                          int branchId) {
        return getClientByPhoneNumberOrName(
                companyId,
                phone,
                name,
                date,
                shiftStartTime,
                branchId == 0 ? null : List.of(branchId)
        );
    }

    public ArrayList<Client> getLatestClients(int companyId, int max, int branchId) {
        return getLatestClients(companyId, max, branchId == 0 ? null : List.of(branchId));
    }

    public ArrayList<Client> getLatestClients(int companyId, int max, List<Integer> branchIds) {
        return getLatestClients(companyId, max, branchIds, MAX_LOOKUP_ROWS);
    }

    public ArrayList<Client> getLatestClientsForPlatform(int companyId, int max, int branchId) {
        return getLatestClients(
                companyId,
                max,
                branchId == 0 ? null : List.of(branchId),
                MAX_PLATFORM_DETAIL_ROWS);
    }

    private ArrayList<Client> getLatestClients(
            int companyId, int max, List<Integer> branchIds, int hardLimit) {
        try {
            StringBuilder queryBuilder = new StringBuilder(
                    "SELECT c.c_id, c.\"clientName\", c.\"clientPhone\", c.gender, c.description, " +
                            "c.\"branchId\", b.\"branchName\", c.\"registeredTime\" FROM ")
                    .append(TenantSqlIdentifiers.clientTable(companyId))
                    .append(" c LEFT JOIN public.\"Branch\" b ON b.\"branchId\" = c.\"branchId\"");

            List<Object> params = new ArrayList<>();
            appendBranchScope(queryBuilder, params, branchIds, false);

            queryBuilder.append(" ORDER BY c.c_id DESC LIMIT ?");
            params.add(Math.max(1, Math.min(max, hardLimit)));

            return new ArrayList<>(jdbcTemplate.query(queryBuilder.toString(), params.toArray(), getClientRowMapper()));
        } catch (Exception e) {
            log.error("Failed to fetch latest clients for company {} branches {}", companyId, branchIds, e);
            return new ArrayList<>();
        }
    }

    public Client getClientById(int companyId, int branchId, int clientId) {
        return getClientById(companyId, branchId == 0 ? null : List.of(branchId), clientId);
    }

    public Client getClientById(int companyId, List<Integer> branchIds, int clientId) {
        try {
            StringBuilder queryBuilder = new StringBuilder(
                    "SELECT c.c_id, c.\"clientName\", c.\"clientPhone\", c.gender, c.description, " +
                            "c.\"branchId\", b.\"branchName\", c.\"registeredTime\" FROM ")
                    .append(TenantSqlIdentifiers.clientTable(companyId))
                    .append(" c LEFT JOIN public.\"Branch\" b ON b.\"branchId\" = c.\"branchId\"")
                    .append(" WHERE ");

            List<Object> params = new ArrayList<>();
            appendBranchScope(queryBuilder, params, branchIds, true);

            queryBuilder.append("c.c_id = ?");
            params.add(clientId);

            return jdbcTemplate.queryForObject(queryBuilder.toString(), params.toArray(), getClientRowMapper());
        } catch (EmptyResultDataAccessException ex) {
            return null;
        } catch (Exception e) {
            log.error("Failed to fetch client {} for company {} branches {}", clientId, companyId, branchIds, e);
            return null;
        }
    }

    public String addClient(int companyId, String clientName, String phoneNumber, int branchId, String gender, String desc) {
        try {
            String checkExist = checkExistClientName(companyId, phoneNumber);
            if (checkExist != null) {
                String[] parts = checkExist.split(" ,");
                if (parts.length > 1 && parts[1].length() > 10) {
                    return "The " + parts[1] + " is taken by: " + parts[0];
                }
                return "The Client Name exists: " + checkExist;
            }

            String query = "INSERT INTO " + TenantSqlIdentifiers.clientTable(companyId) +
                    " (\"clientName\", \"clientPhone\", gender, description, \"branchId\", \"registeredTime\") VALUES (?, ?, ?, ?, ?, ?)";
            jdbcTemplate.update(query, clientName, phoneNumber, gender, desc, branchId, new Timestamp(System.currentTimeMillis()));
            return "The Client added! " + clientName;
        } catch (Exception e) {
            log.error("Failed to create client for company {} branch {}", companyId, branchId, e);
            return "The user not added -> error in server!";
        }
    }

    public String updateClient(int companyId, Client client, int branchId) {
        try {
            String query = "UPDATE " + TenantSqlIdentifiers.clientTable(companyId) +
                    " SET \"clientName\" = ?, \"clientPhone\" = ?, gender = ?, description = ?, \"branchId\" = ? WHERE c_id = ?";
            jdbcTemplate.update(query, client.getClientName(), client.getClientPhone(), client.getGender(), client.getDescription(), branchId, client.getClientId());
            return "The client updated successfully.";
        } catch (Exception e) {
            log.error("Failed to update client {} for company {}", client.getClientId(), companyId, e);
            return "The client was not updated due to an error.";
        }
    }

    public boolean deleteClient(int companyId, int clientId, int branchId) {
        try {
            String query = "DELETE FROM " + TenantSqlIdentifiers.clientTable(companyId) + " WHERE c_id = ?";
            jdbcTemplate.update(query, clientId);
            return true;
        } catch (Exception e) {
            log.error("Failed to delete client {} for company {} branch {}", clientId, companyId, branchId, e);
            return false;
        }
    }

    public int countNewClientsByDay(int companyId, int branchId, String dateStr) {
        try {
            LocalDate date = LocalDate.parse(dateStr);
            LocalDateTime dayStart = date.atStartOfDay();
            LocalDateTime dayEnd = dayStart.plusDays(1);

            String sql = "SELECT COUNT(*)::integer FROM " + TenantSqlIdentifiers.clientTable(companyId) +
                    " WHERE \"branchId\" = ? AND \"registeredTime\" >= ? AND \"registeredTime\" < ?";
            return jdbcTemplate.queryForObject(sql, Integer.class, branchId, Timestamp.valueOf(dayStart), Timestamp.valueOf(dayEnd));
        } catch (Exception e) {
            log.error("Failed to count new clients for company {} branch {} on {}", companyId, branchId, dateStr, e);
            return 0;
        }
    }

    public HashMap<String, ArrayList<String>> getClientsByYear(int companyId, int branchId) {
        try {
            StringBuilder queryBuilder = new StringBuilder(
                    "SELECT count(c_id) AS numClients, TO_CHAR(date_trunc('month', \"registeredTime\"), 'Mon') AS mon FROM ")
                    .append(TenantSqlIdentifiers.clientTable(companyId))
                    .append(" WHERE ");

            List<Object> params = new ArrayList<>();
            if (branchId != 0) {
                queryBuilder.append("\"branchId\" = ? AND ");
                params.add(branchId);
            }

            queryBuilder.append("date_trunc('year', \"registeredTime\") = date_trunc('year', now()::timestamp) GROUP BY mon");

            HashMap<String, ArrayList<String>> result = new HashMap<>();
            ArrayList<String> counts = new ArrayList<>();
            ArrayList<String> months = new ArrayList<>();

            jdbcTemplate.query(queryBuilder.toString(), params.toArray(), rs -> {
                counts.add(String.valueOf(rs.getInt("numClients")));
                months.add(rs.getString("mon"));
            });

            result.put("labels", months);
            result.put("data", counts);
            return result;
        } catch (Exception e) {
            log.error("Failed to fetch clients by year for company {} branch {}", companyId, branchId, e);
            return new HashMap<>();
        }
    }

    private RowMapper<Client> getClientRowMapper() {
        return (rs, rowNum) -> new Client(
                rs.getInt("c_id"),
                rs.getString("clientName"),
                rs.getString("clientPhone"),
                rs.getString("gender"),
                rs.getString("description"),
                rs.getInt("branchId"),
                rs.getString("branchName"),
                rs.getTimestamp("registeredTime")
        );
    }

    private void appendBranchScope(StringBuilder queryBuilder, List<Object> params,
                                   List<Integer> branchIds, boolean whereAlreadyPresent) {
        if (branchIds == null) {
            return;
        }

        List<Integer> normalizedBranchIds = branchIds.stream()
                .filter(branchId -> branchId != null && branchId > 0)
                .distinct()
                .toList();

        if (!whereAlreadyPresent) {
            queryBuilder.append(" WHERE ");
        }

        if (normalizedBranchIds.isEmpty()) {
            queryBuilder.append("1 = 0");
        } else {
            queryBuilder.append("c.\"branchId\" IN (")
                    .append(String.join(",", java.util.Collections.nCopies(normalizedBranchIds.size(), "?")))
                    .append(")");
            params.addAll(normalizedBranchIds);
        }

        if (whereAlreadyPresent) {
            queryBuilder.append(" AND ");
        }
    }
}
