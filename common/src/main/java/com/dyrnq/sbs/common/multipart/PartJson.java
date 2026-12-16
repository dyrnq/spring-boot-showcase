package com.dyrnq.sbs.common.multipart;

import java.util.Objects;

public class PartJson {

    private String token;

    private String sign;

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public String getSign() {
        return sign;
    }

    public void setSign(String sign) {
        this.sign = sign;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        PartJson that = (PartJson) o;
        return Objects.equals(token, that.token) && Objects.equals(sign, that.sign);
    }

    @Override
    public int hashCode() {
        return Objects.hash(token, sign);
    }

    @Override
    public String toString() {
        return "PartJson(token=" + token + ", sign=" + sign + ")";
    }
}
