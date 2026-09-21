package com.example.valueinsoftbackend.Model.Response;

import com.example.valueinsoftbackend.Model.User;
import java.sql.Timestamp;

/** Public profile projection: credentials never enter the response model. */
public record UserResponse(int userId, String userName, String email, String firstName,
                           String lastName, String userPhone, String role, int gender,
                           int branchId, Timestamp creationTime, boolean passwordResetRequired) {
    public static UserResponse from(User user) {
        return new UserResponse(user.getUserId(), user.getUserName(), user.getEmail(),
                user.getFirstName(), user.getLastName(), user.getUserPhone(), user.getRole(),
                user.getGender(), user.getBranchId(), user.getCreationTime(), user.isPasswordResetRequired());
    }
}
