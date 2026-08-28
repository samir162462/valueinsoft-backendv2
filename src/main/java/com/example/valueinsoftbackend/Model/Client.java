package com.example.valueinsoftbackend.Model;

import java.sql.Timestamp;

public class Client {
    int clientId;
    String clientName;
    String clientPhone;
    String gender;
    String description;
    int branchId;
    String branchName;
    Timestamp registeredTime;

    public Client(int clientId, String clientName, String clientPhone, String gender, String description,
                  int branchId, String branchName, Timestamp registeredTime) {
        this.clientId = clientId;
        this.clientName = clientName;
        this.clientPhone = clientPhone;
        this.gender = gender;
        this.description = description;
        this.branchId = branchId;
        this.branchName = branchName;
        this.registeredTime = registeredTime;
    }

    public int getBranchId() {
        return branchId;
    }

    public void setBranchId(int branchId) {
        this.branchId = branchId;
    }

    public String getBranchName() {
        return branchName;
    }

    public void setBranchName(String branchName) {
        this.branchName = branchName;
    }

    public Timestamp getRegisteredTime() {
        return registeredTime;
    }

    public void setRegisteredTime(Timestamp registeredTime) {
        this.registeredTime = registeredTime;
    }

    public int getClientId() {
        return clientId;
    }

    public void setClientId(int clientId) {
        this.clientId = clientId;
    }

    public String getClientName() {
        return clientName;
    }

    public void setClientName(String clientName) {
        this.clientName = clientName;
    }

    public String getClientPhone() {
        return clientPhone;
    }

    public void setClientPhone(String clientPhone) {
        this.clientPhone = clientPhone;
    }

    public String getGender() {
        return gender;
    }

    public void setGender(String gender) {
        this.gender = gender;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    @Override
    public String toString() {
        return "Client{" +
                "clientId=" + clientId +
                ", clientName='" + clientName + '\'' +
                ", clientPhone='" + clientPhone + '\'' +
                ", gender='" + gender + '\'' +
                ", description='" + description + '\'' +
                ", branchId=" + branchId +
                ", branchName='" + branchName + '\'' +
                ", registeredTime=" + registeredTime +
                '}';
    }
}
