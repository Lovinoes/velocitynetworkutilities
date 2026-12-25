package de.lovinoes.networkutilitiescommon.config;

public enum DatabaseType {
    POSTGRESQL,
    MARIADB,
    MYSQL,
    SQLITE;

    /** MariaDB and MySQL have their own spelling for a few things; PostgreSQL and SQLite share one. */
    public boolean isMySqlFamily() {
        return this == MARIADB || this == MYSQL;
    }
}
