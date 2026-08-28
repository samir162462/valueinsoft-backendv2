/*
 * Copyright (c) Samir Filifl
 */

package com.example.valueinsoftbackend.DatabaseRequests.DbMoney;

import com.example.valueinsoftbackend.Model.Sales.ClientReceipt;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.math.BigDecimal;

@Repository
public class DBMClientReceipt {

    private static final org.springframework.jdbc.core.RowMapper<ClientReceipt> RECEIPT_ROW_MAPPER =
            (rs, rowNum) -> new ClientReceipt(
                    rs.getInt("crId"), rs.getString("type"), rs.getBigDecimal("amount"),
                    rs.getTimestamp("time"), rs.getString("userName"),
                    rs.getInt("clientId"), rs.getInt("branchId"));

    private final JdbcTemplate jdbcTemplate;

    public DBMClientReceipt(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public ArrayList<ClientReceipt> getClientReceipts(int companyId, int clientId) {
        String sql = "SELECT \"crId\", type, amount::money::numeric AS amount, \"time\", \"userName\", \"clientId\", \"branchId\" " +
                "FROM " + TenantSqlIdentifiers.clientReceiptsTable(companyId) +
                " WHERE \"clientId\" = ? ORDER BY \"time\" DESC, \"crId\" DESC";

        return new ArrayList<>(jdbcTemplate.query(sql, (rs, rowNum) -> new ClientReceipt(
                rs.getInt("crId"),
                rs.getString("type"),
                rs.getBigDecimal("amount"),
                rs.getTimestamp("time"),
                rs.getString("userName"),
                rs.getInt("clientId"),
                rs.getInt("branchId")
        ), clientId));
    }

    public ArrayList<ClientReceipt> getClientReceiptsByTime(int companyId, int branchId, Timestamp startTime, Timestamp endTime) {
        String sql = "SELECT \"crId\", type, amount::money::numeric AS amount, \"time\", \"userName\", \"clientId\", \"branchId\" " +
                "FROM " + TenantSqlIdentifiers.clientReceiptsTable(companyId) +
                " WHERE \"branchId\" = ? AND \"time\" BETWEEN ? AND ?" +
                " ORDER BY \"time\" DESC, \"crId\" DESC";

        return new ArrayList<>(jdbcTemplate.query(sql, (rs, rowNum) -> new ClientReceipt(
                rs.getInt("crId"),
                rs.getString("type"),
                rs.getBigDecimal("amount"),
                rs.getTimestamp("time"),
                rs.getString("userName"),
                rs.getInt("clientId"),
                rs.getInt("branchId")
        ), branchId, startTime, endTime));
    }

    public List<ClientReceipt> findClientReceiptsPage(int companyId,
                                                      int clientId,
                                                      Timestamp beforeTime,
                                                      Integer beforeId,
                                                      int limit) {
        return findClientReceiptsPage(companyId, clientId, null, beforeTime, beforeId, limit);
    }

    public List<ClientReceipt> findClientReceiptsPage(int companyId,
                                                      int clientId,
                                                      Integer branchId,
                                                      Timestamp beforeTime,
                                                      Integer beforeId,
                                                      int limit) {
        int boundedLimit = Math.max(1, Math.min(limit, 201));
        String branchFilter = branchId == null ? "" : " AND \"branchId\" = ?";
        String cursor = beforeTime == null
                ? ""
                : " AND (\"time\" < ? OR (\"time\" = ? AND \"crId\" < ?))";
        String sql = "SELECT \"crId\", type, amount::money::numeric AS amount, \"time\", \"userName\", \"clientId\", \"branchId\" " +
                "FROM " + TenantSqlIdentifiers.clientReceiptsTable(companyId) +
                " WHERE \"clientId\" = ?" + branchFilter + cursor +
                " ORDER BY \"time\" DESC, \"crId\" DESC LIMIT ?";
        if (beforeTime == null) {
            return branchId == null
                    ? jdbcTemplate.query(sql, RECEIPT_ROW_MAPPER, clientId, boundedLimit)
                    : jdbcTemplate.query(sql, RECEIPT_ROW_MAPPER, clientId, branchId, boundedLimit);
        }
        return branchId == null
                ? jdbcTemplate.query(sql, RECEIPT_ROW_MAPPER,
                        clientId, beforeTime, beforeTime, beforeId, boundedLimit)
                : jdbcTemplate.query(sql, RECEIPT_ROW_MAPPER,
                        clientId, branchId, beforeTime, beforeTime, beforeId, boundedLimit);
    }

    public List<ClientReceipt> findBranchReceiptsPage(int companyId,
                                                      int branchId,
                                                      Timestamp startTime,
                                                      Timestamp endTime,
                                                      Timestamp beforeTime,
                                                      Integer beforeId,
                                                      int limit) {
        int boundedLimit = Math.max(1, Math.min(limit, 201));
        String cursor = beforeTime == null
                ? ""
                : " AND (\"time\" < ? OR (\"time\" = ? AND \"crId\" < ?))";
        String sql = "SELECT \"crId\", type, amount::money::numeric AS amount, \"time\", \"userName\", \"clientId\", \"branchId\" " +
                "FROM " + TenantSqlIdentifiers.clientReceiptsTable(companyId) +
                " WHERE \"branchId\" = ? AND \"time\" BETWEEN ? AND ?" + cursor +
                " ORDER BY \"time\" DESC, \"crId\" DESC LIMIT ?";
        if (beforeTime == null) {
            return jdbcTemplate.query(
                    sql, RECEIPT_ROW_MAPPER, branchId, startTime, endTime, boundedLimit);
        }
        return jdbcTemplate.query(
                sql, RECEIPT_ROW_MAPPER, branchId, startTime, endTime,
                beforeTime, beforeTime, beforeId, boundedLimit);
    }

    public ClientReceiptTotals getClientReceiptTotals(int companyId, int clientId) {
        return getClientReceiptTotals(companyId, clientId, null);
    }

    public ClientReceiptTotals getClientReceiptTotals(int companyId, int clientId, Integer branchId) {
        String branchFilter = branchId == null ? "" : " AND \"branchId\" = ?";
        String sql = "SELECT COUNT(*) total_count, COALESCE(SUM(amount::money::numeric), 0) total_amount FROM " +
                TenantSqlIdentifiers.clientReceiptsTable(companyId) + " WHERE \"clientId\" = ?" + branchFilter;
        return branchId == null
                ? jdbcTemplate.queryForObject(sql, (rs, rowNum) -> new ClientReceiptTotals(
                        rs.getLong("total_count"), rs.getBigDecimal("total_amount")), clientId)
                : jdbcTemplate.queryForObject(sql, (rs, rowNum) -> new ClientReceiptTotals(
                        rs.getLong("total_count"), rs.getBigDecimal("total_amount")), clientId, branchId);
    }

    public ClientReceiptTotals getBranchReceiptTotals(int companyId,
                                                      int branchId,
                                                      Timestamp startTime,
                                                      Timestamp endTime) {
        String sql = "SELECT COUNT(*) total_count, COALESCE(SUM(amount::money::numeric), 0) total_amount FROM " +
                TenantSqlIdentifiers.clientReceiptsTable(companyId) +
                " WHERE \"branchId\" = ? AND \"time\" BETWEEN ? AND ?";
        return jdbcTemplate.queryForObject(sql, (rs, rowNum) -> new ClientReceiptTotals(
                rs.getLong("total_count"), rs.getBigDecimal("total_amount")),
                branchId, startTime, endTime);
    }

    public record ClientReceiptTotals(long count, BigDecimal amount) {
    }

    public ClientReceipt createClientReceipt(int companyId, ClientReceipt clientReceipt) {
        String sql = "INSERT INTO " + TenantSqlIdentifiers.clientReceiptsTable(companyId) +
                " (type, amount, \"time\", \"userName\", \"clientId\", \"branchId\") VALUES (?, ?, ?, ?, ?, ?) " +
                "RETURNING \"crId\", type, amount::money::numeric AS amount, \"time\", \"userName\", \"clientId\", \"branchId\"";

        return jdbcTemplate.queryForObject(
                sql,
                (rs, rowNum) -> new ClientReceipt(
                        rs.getInt("crId"),
                        rs.getString("type"),
                        rs.getBigDecimal("amount"),
                        rs.getTimestamp("time"),
                        rs.getString("userName"),
                        rs.getInt("clientId"),
                        rs.getInt("branchId")),
                clientReceipt.getType(),
                clientReceipt.getAmount(),
                clientReceipt.getTime(),
                clientReceipt.getUserName(),
                clientReceipt.getClientId(),
                clientReceipt.getBranchId()
        );
    }
}
