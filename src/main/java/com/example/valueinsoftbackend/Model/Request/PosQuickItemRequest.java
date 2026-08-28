package com.example.valueinsoftbackend.Model.Request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class PosQuickItemRequest {

    @NotBlank(message = "name is required")
    @Size(max = 240, message = "name must be 240 characters or fewer")
    private String name;

    @Positive(message = "price must be positive")
    private int price;
}
