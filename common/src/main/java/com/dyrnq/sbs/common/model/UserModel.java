package com.dyrnq.sbs.common.model;

import java.util.Objects;

public class UserModel {

    private String name;

    private String phone;

    private String remark;

    private String address;

    private int age;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getPhone() {
        return phone;
    }

    public void setPhone(String phone) {
        this.phone = phone;
    }

    public String getRemark() {
        return remark;
    }

    public void setRemark(String remark) {
        this.remark = remark;
    }

    public String getAddress() {
        return address;
    }

    public void setAddress(String address) {
        this.address = address;
    }

    public int getAge() {
        return age;
    }

    public void setAge(int age) {
        this.age = age;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        UserModel that = (UserModel) o;
        return age == that.age
                && Objects.equals(name, that.name)
                && Objects.equals(phone, that.phone)
                && Objects.equals(remark, that.remark)
                && Objects.equals(address, that.address);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, phone, remark, address, age);
    }

    @Override
    public String toString() {
        return "UserModel(name=" + name + ", phone=" + phone + ", remark=" + remark
                + ", address=" + address + ", age=" + age + ")";
    }
}
