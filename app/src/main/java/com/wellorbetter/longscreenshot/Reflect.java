package com.wellorbetter.longscreenshot;

import java.lang.reflect.Method;
import java.lang.reflect.Field;

final class Reflect {
    static Method method(Class<?> type, String name, Class<?>... parameters)
            throws ReflectiveOperationException {
        Method method = type.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }

    static Object field(Object receiver, String name) throws ReflectiveOperationException {
        return field(receiver.getClass(), receiver, name);
    }

    static Object field(Class<?> type, Object receiver, String name)
            throws ReflectiveOperationException {
        return property(type, name).get(receiver);
    }

    static Field property(Class<?> type, String name)
            throws ReflectiveOperationException {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private Reflect() {}
}
