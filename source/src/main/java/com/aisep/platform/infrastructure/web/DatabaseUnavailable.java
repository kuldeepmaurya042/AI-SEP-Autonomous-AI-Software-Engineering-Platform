package com.aisep.platform.infrastructure.web;

import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTransientConnectionException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;

/** Recognizes failures caused by the database being unreachable (ERR-10). */
final class DatabaseUnavailable {

    static final String RETRY_AFTER_SECONDS = "30";
    static final String DETAIL = "The database is not available at the moment. Try again shortly.";

    private DatabaseUnavailable() {}

    static boolean is(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof DataAccessResourceFailureException || t instanceof CannotCreateTransactionException
                    || t instanceof SQLTransientConnectionException || t instanceof SQLNonTransientConnectionException) {
                return true;
            }
            if (t instanceof java.sql.SQLException sql && sql.getSQLState() != null && sql.getSQLState().startsWith("08")) {
                return true; // SQLSTATE class 08: connection exception
            }
            if (t instanceof java.sql.SQLException && "Connection is closed".equals(t.getMessage())) {
                return true; // the pool's connection proxy after the database went away
            }
            if ("org.hibernate.exception.JDBCConnectionException".equals(t.getClass().getName())) {
                return true;
            }
        }
        return false;
    }
}
