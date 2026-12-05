package net.rwhps.server.struct.list;
public class Seq<T> extends java.util.ArrayList<T> {
    @SuppressWarnings("unchecked") public T[] toArray(Class<T> type) {
        return super.toArray((T[]) java.lang.reflect.Array.newInstance(type, size()));
    }
}
