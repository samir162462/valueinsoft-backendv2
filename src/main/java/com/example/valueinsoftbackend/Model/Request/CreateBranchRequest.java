package com.example.valueinsoftbackend.Model.Request;

import com.fasterxml.jackson.annotation.JsonAlias;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public class CreateBranchRequest {

    @JsonAlias("CompanyId")
    @Positive(message = "CompanyId must be positive")
    private int companyId;

    @NotBlank(message = "branchName is required")
    @Size(max = 25, message = "branchName must not exceed 25 characters")
    private String branchName;

    @NotBlank(message = "branchLocation is required")
    @Size(max = 30, message = "branchLocation must not exceed 30 characters")
    private String branchLocation;

    @Size(max = 30, message = "branchMajor must not exceed 30 characters")
    private String branchMajor = "Mobiles";

    private UUID creationRequestId;

    public CreateBranchRequest() {
    }

    public int getCompanyId() {
        return companyId;
    }

    public void setCompanyId(int companyId) {
        this.companyId = companyId;
    }

    public String getBranchName() {
        return branchName;
    }

    public void setBranchName(String branchName) {
        this.branchName = branchName;
    }

    public String getBranchLocation() {
        return branchLocation;
    }

    public void setBranchLocation(String branchLocation) {
        this.branchLocation = branchLocation;
    }

    public String getBranchMajor() {
        return branchMajor;
    }

    public void setBranchMajor(String branchMajor) {
        this.branchMajor = branchMajor;
    }

    public UUID getCreationRequestId() {
        return creationRequestId;
    }

    public void setCreationRequestId(UUID creationRequestId) {
        this.creationRequestId = creationRequestId;
    }
}
