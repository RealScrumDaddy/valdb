package ch.muhmenthaler.valdb.repository;

import ch.muhmenthaler.valdb.model.db.Database;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;
import java.util.function.ToIntFunction;

/** Small helpers shared by the repositories. */
final class Repos {

    private Repos() {}

    @FunctionalInterface
    interface SqlWork<T> {
        T run(Connection conn) throws SQLException;
    }

    @FunctionalInterface
    interface SqlAction {
        void run(Connection conn) throws SQLException;
    }

    /**
     * Runs the work as one transaction: everything is committed, or nothing is.
     * If a transaction is already running (a repository method calling another one),
     * the work simply joins it, so the outer caller decides when to commit.
     */
    static <T> T inTransaction(SqlWork<T> work) throws SQLException {
        Connection conn = Database.get();
        if (!conn.getAutoCommit()) {
            return work.run(conn);   // already inside a transaction: join it
        }
        conn.setAutoCommit(false);
        try {
            T result = work.run(conn);
            conn.commit();
            return result;
        } catch (SQLException | RuntimeException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(true);
        }
    }

    /** Same as inTransaction, for work that returns nothing. */
    static void runInTransaction(SqlAction action) throws SQLException {
        inTransaction(conn -> {
            action.run(conn);
            return null;
        });
    }

    /** "?,?,?" with n question marks, for IN (...) clauses. */
    static String placeholders(int n) {
        return String.join(",", Collections.nCopies(n, "?"));
    }

    /**
     * Sorts items into the order of ids. Needed because "WHERE id IN (...)" returns rows
     * in whatever order SQLite likes (usually by id), not in the order you asked for.
     */
    static <T> List<T> inRequestedOrder(List<Integer> ids, List<T> items, ToIntFunction<T> idOf) {
        Map<Integer, Integer> position = new HashMap<>();
        for (int i = 0; i < ids.size(); i++) position.putIfAbsent(ids.get(i), i);
        List<T> sorted = new ArrayList<>(items);
        sorted.sort(Comparator.comparingInt(item -> position.get(idOf.applyAsInt(item))));
        return sorted;
    }
}
