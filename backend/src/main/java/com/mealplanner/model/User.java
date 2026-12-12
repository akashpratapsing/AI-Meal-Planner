package com.mealplanner.model;

import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.Data;
import lombok.RequiredArgsConstructor;

@Data
@RequiredArgsConstructor
@Document(collection = "users")
public class User {

    @Id
    private String id;

    private String name;

    @Indexed(unique = true)
    private String email;
    private String password;
    private List<String> roles;

    // Additional info for Generating Meal Plan
    private String sex;
    private Integer age;
    private Double height;
    private Double weight;
    private String religion;
    private String dietaryPreference;
    private String allergies;

    // Subscription info
    private String currentSubscriptionId;
    private String subscriptionStatus;

    // Profile image
    private String profileImageUrl; // URL from Cloudinary

}
