/*
 * Copyright (c) Samir Filifl
 */

package com.example.valueinsoftbackend.Model;

import java.sql.Timestamp;

public class User {
    int userId;
    String userName;
    transient String userPassword;
    String email;
    String firstName;
    String lastName;
    String userPhone;
    String role;
    int gender;
    int branchId;
    Timestamp creationTime;
    boolean passwordResetRequired;
    transient long credentialVersion;
    @com.fasterxml.jackson.annotation.JsonIgnore
    public long getCredentialVersion() { return credentialVersion; }
    public void setCredentialVersion(long value) { credentialVersion = value; }



    public User(int userId, String userName, String userPassword, String email, String firstName, String lastName, String userPhone, String role, int gender, int branchId, Timestamp creationTime) {
        this(userId, userName, userPassword, email, firstName, lastName, userPhone, role, gender, branchId, creationTime, false);
    }

    public User(int userId, String userName, String userPassword, String email, String firstName, String lastName, String userPhone, String role, int gender, int branchId, Timestamp creationTime, boolean passwordResetRequired) {
        this.userId = userId;
        this.userName = userName;
        this.userPassword = userPassword;
        this.email = email;
        this.firstName = firstName;
        this.lastName = lastName;
        this.userPhone = userPhone;
        this.role = role;
        this.gender = gender;
        this.branchId = branchId;
        this.creationTime = creationTime;
        this.passwordResetRequired = passwordResetRequired;
    }

    public int getUserId() {
        return userId;
    }

    public void setUserId(int userId) {
        this.userId = userId;
    }

    public String getUserName() {
        return userName;
    }

    public Timestamp getCreationTime() {
        return creationTime;
    }

    public void setCreationTime(Timestamp creationTime) {
        this.creationTime = creationTime;
    }

    public void setUserName(String userName) {
        this.userName = userName;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    @io.swagger.v3.oas.annotations.media.Schema(hidden = true)
    public String getUserPassword() {
        return userPassword;
    }

    public void setUserPassword(String userPassword) {
        this.userPassword = userPassword;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getFirstName() {
        return firstName;
    }

    public void setFirstName(String firstName) {
        this.firstName = firstName;
    }

    public String getLastName() {
        return lastName;
    }

    public void setLastName(String lastName) {
        this.lastName = lastName;
    }

    public String getUserPhone() {
        return userPhone;
    }

    public void setUserPhone(String userPhone) {
        this.userPhone = userPhone;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public int getGender() {
        return gender;
    }

    public void setGender(int gender) {
        this.gender = gender;
    }

    public int getBranchId() {
        return branchId;
    }

    public void setBranchId(int branchId) {
        this.branchId = branchId;
    }

    public boolean isPasswordResetRequired() {
        return passwordResetRequired;
    }

    public void setPasswordResetRequired(boolean passwordResetRequired) {
        this.passwordResetRequired = passwordResetRequired;
    }
}
