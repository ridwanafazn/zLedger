package com.kiosq.zledger.infrastructure.db;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/**
 * Oracle menyimpan id sebagai {@code RAW(16)} dan driver-nya tidak mengenal {@link UUID}. Class ini menerjemahkannya di
 * koneksi, jadi SQL di modul tetap sama untuk kedua database.
 */
class OracleDataSource extends DelegatingDataSource {

    OracleDataSource(DataSource target) {
        super(target);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return wrap(Connection.class, super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return wrap(Connection.class, super.getConnection(username, password));
    }

    private static <T> T wrap(Class<T> type, T target) {
        InvocationHandler handler = (proxy, method, args) -> call(target, method, args);
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private static Object call(Object target, Method method, Object[] args) throws Throwable {
        if (target instanceof ResultSet rows && args != null && args.length == 2 && args[1] == UUID.class
                && method.getName().equals("getObject")) {
            return uuid(args[0] instanceof Integer index ? rows.getBytes(index) : rows.getBytes((String) args[0]));
        }
        if (target instanceof PreparedStatement statement && args != null && args.length >= 2
                && args[1] instanceof UUID id && method.getName().equals("setObject")) {
            statement.setBytes((Integer) args[0], bytes(id));
            return null;
        }
        try {
            Object result = method.invoke(target, args);
            // Bukan CallableStatement, yang turunan PreparedStatement dan tidak dipakai modul.
            if (result instanceof PreparedStatement statement && method.getReturnType() == PreparedStatement.class) {
                return wrap(PreparedStatement.class, statement);
            }
            return result instanceof ResultSet rows && target instanceof PreparedStatement
                    ? wrap(ResultSet.class, rows) : result;
        } catch (InvocationTargetException ex) {
            throw ex.getCause();
        }
    }

    static byte[] bytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    static UUID uuid(byte[] raw) {
        if (raw == null) {
            return null;
        }
        ByteBuffer buffer = ByteBuffer.wrap(raw);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    @Component
    @ConditionalOnProperty(name = "app.database", havingValue = "oracle")
    static class Installer implements BeanPostProcessor {

        @Override
        public Object postProcessAfterInitialization(Object bean, String name) {
            return bean instanceof DataSource source && !(bean instanceof OracleDataSource)
                    ? new OracleDataSource(source) : bean;
        }
    }
}
