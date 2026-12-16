package com.dyrnq.sbs.common.dto;

import java.util.Objects;

public class ResponseData {

    private String field1;

    private int field2;

    public ResponseData(String field1, int field2) {
        this.field1 = field1;
        this.field2 = field2;
    }

    public String getField1() {
        return field1;
    }

    public void setField1(String field1) {
        this.field1 = field1;
    }

    public int getField2() {
        return field2;
    }

    public void setField2(int field2) {
        this.field2 = field2;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        ResponseData that = (ResponseData) o;
        if (field2 != that.field2) {
            return false;
        }
        return Objects.equals(field1, that.field1);
    }

    @Override
    public int hashCode() {
        return Objects.hash(field1, field2);
    }

    @Override
    public String toString() {
        return "ResponseData(field1=" + field1 + ", field2=" + field2 + ")";
    }
}
