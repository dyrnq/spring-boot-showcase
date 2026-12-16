package com.dyrnq.sbs.common.dto;

import java.util.Objects;

public class ResponseDTO<T> {

    private String metaData;

    private T data;

    public String getMetaData() {
        return metaData;
    }

    public void setMetaData(String metaData) {
        this.metaData = metaData;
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
        ResponseDTO<?> that = (ResponseDTO<?>) o;
        return Objects.equals(metaData, that.metaData) && Objects.equals(data, that.data);
    }

    @Override
    public int hashCode() {
        return Objects.hash(metaData, data);
    }

    @Override
    public String toString() {
        return "ResponseDTO(metaData=" + metaData + ", data=" + data + ")";
    }
}
