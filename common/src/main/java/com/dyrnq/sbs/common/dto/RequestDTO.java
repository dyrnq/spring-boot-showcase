package com.dyrnq.sbs.common.dto;

import java.util.Objects;

public class RequestDTO<T> {

    private String source;

    private T data;

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public T getData() {
        return data;
    }

    public void setData(T data) {
        this.data = data;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        RequestDTO<?> that = (RequestDTO<?>) o;
        return Objects.equals(source, that.source) && Objects.equals(data, that.data);
    }

    @Override
    public int hashCode() {
        return Objects.hash(source, data);
    }

    @Override
    public String toString() {
        return "RequestDTO(source=" + source + ", data=" + data + ")";
    }
}
