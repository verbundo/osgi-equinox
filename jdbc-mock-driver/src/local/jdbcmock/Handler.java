package local.jdbcmock;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.SQLFeatureNotSupportedException;

/** Base for the JDBC proxies: Object and Wrapper methods, and what to do with methods not implemented. */
abstract class Handler implements InvocationHandler {

    /** If true, unknown methods return defaults (null/0/false); otherwise unknown non-void methods throw. */
    private final boolean lenient;

    Handler(boolean lenient) {
        this.lenient = lenient;
    }

    @SuppressWarnings("unchecked")
    static <T> T proxy(Class<T> iface, Handler h) {
        return (T) Proxy.newProxyInstance(MockDriver.class.getClassLoader(), new Class<?>[] { iface }, h);
    }

    @Override
    public final Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
        String n = m.getName();
        Object[] a = args == null ? new Object[0] : args;
        if (m.getDeclaringClass() == Object.class) {
            if (n.equals("equals")) return proxy == a[0];
            if (n.equals("hashCode")) return System.identityHashCode(proxy);
            if (n.equals("toString")) return describe();
        }
        if (n.equals("unwrap") && a.length == 1) {
            Class<?> c = (Class<?>) a[0];
            if (c.isInstance(proxy)) return proxy;
            throw new java.sql.SQLException("Not a wrapper for " + c.getName());
        }
        if (n.equals("isWrapperFor") && a.length == 1) {
            return ((Class<?>) a[0]).isInstance(proxy);
        }
        try {
            return handle(proxy, m, n, a);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /** Returns NOT_HANDLED for methods this handler does not implement. */
    protected abstract Object handle(Object proxy, Method m, String name, Object[] args) throws Exception;

    protected abstract String describe();

    static final Object NOT_HANDLED = new Object();

    /** Result for a method the subclass did not handle. */
    protected final Object fallback(Method m) throws SQLFeatureNotSupportedException {
        Class<?> r = m.getReturnType();
        if (r == void.class) {
            return null;
        }
        if (!lenient) {
            throw new SQLFeatureNotSupportedException("JDBC mock driver does not support " + m.getDeclaringClass().getSimpleName() + "." + m.getName());
        }
        return defaultValue(r);
    }

    static Object defaultValue(Class<?> r) {
        if (r == boolean.class) return Boolean.FALSE;
        if (r == int.class) return 0;
        if (r == long.class) return 0L;
        if (r == short.class) return (short) 0;
        if (r == byte.class) return (byte) 0;
        if (r == double.class) return 0d;
        if (r == float.class) return 0f;
        if (r == char.class) return (char) 0;
        if (r == String.class) return "";
        if (r == java.sql.ResultSet.class) return MockResultSet.empty(null);
        return null;
    }
}
