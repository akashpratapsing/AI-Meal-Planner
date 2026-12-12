package com.mealplanner.service.impl;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.mealplanner.dto.CreateUserRequest;
import com.mealplanner.model.Role;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.aggregation.AggregationResults;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.mealplanner.dto.UserDTO;
import com.mealplanner.exceptions.UserNotFoundException;
import com.mealplanner.model.SubscriptionPlan;
import com.mealplanner.model.User;
import com.mealplanner.repository.UserRepository;
import com.mealplanner.service.UserService;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;

@Service
public class UserServiceImpl implements UserService {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ImageUploadService imageUploadService;

    @Autowired
    private PasswordEncoder encoder;

    @Autowired
    private MongoTemplate mongoTemplate;

    private static final long MAX_IMAGE_BYTES = 5L * 1024 * 1024;
    private static final Set<String> ALLOWED_IMAGE_TYPES = Set.of(
            "image/jpeg", "image/jpg", "image/png", "image/webp"
    );

    @Override
    @PreAuthorize("#userId == authentication.principal.id or hasRole('ADMIN')")
    public String uploadUserProfileImage(String userId, MultipartFile image) {
        if (image == null || image.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Image file is required");
        }
        if (image.getSize() > MAX_IMAGE_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Image size must not exceed 5MB");
        }
        String contentType = image.getContentType();
        if (contentType == null || !ALLOWED_IMAGE_TYPES.contains(contentType.toLowerCase())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only JPG, PNG, and WEBP images are allowed");
        }

        try {
            // Fetch user first to verify existence before uploading
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new UserNotFoundException("User Not Found with id : " + userId));

            // Upload image to Cloudinary
            String imageUrl = imageUploadService.uploadImage(image);
            user.setProfileImageUrl(imageUrl);

            // Save updated user
            userRepository.save(user);

            return imageUrl;

        } catch (UserNotFoundException e) {
            throw e;
        } catch (IOException e) {
            throw new RuntimeException("Error uploading image", e);
        } catch (Exception e) {
            throw new RuntimeException("Unexpected error occurred", e);
        }
    }

    @Override
    @PreAuthorize("hasRole('ADMIN')")
    public boolean createUser(CreateUserRequest dto) {
        if (userRepository.findByEmail(dto.getEmail()).isPresent()) {
            throw new RuntimeException("User already exists with email: " + dto.getEmail());
        }
        if (dto.getPassword() == null || dto.getPassword().isBlank()) {
            throw new IllegalArgumentException("Password is required");
        }

        User user = new User();
        user.setEmail(dto.getEmail());
        user.setName(dto.getName());
        user.setPassword(encoder.encode(dto.getPassword()));
        user.setRoles(Role.normalizeRoles(dto.getRoles()));

        userRepository.save(user);
        return true;
    }


    @Override
    public List<UserDTO> getAllUsers() {
        List<User> users = userRepository.findAll();
        List<UserDTO> dtos = users.stream()
                .map(UserDTO::fromEntity)
                .collect(Collectors.toList());
        return dtos;
    }

    @Override
    @PreAuthorize("#id == authentication.principal.id or hasRole('ADMIN')")
    public UserDTO getUserById(String id) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new UserNotFoundException("User Not Found with id : " + id));
        return UserDTO.fromEntity(user);

    }

    @Override
    @PreAuthorize("#id == authentication.principal.id or hasRole('ADMIN')")
    public UserDTO updateUserById(String id, UserDTO userDTO) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new UserNotFoundException("User Not Found with id : " + id));
        user.setName(userDTO.getName());
        // user.setPassword(userDTO.getPassword());
        // user.setEmail(userDTO.getEmail());
        user.setSex(userDTO.getSex());
        user.setAge(userDTO.getAge());
        user.setAllergies(userDTO.getAllergies());
        user.setHeight(userDTO.getHeight());
        user.setWeight(userDTO.getWeight());
        user.setReligion(userDTO.getReligion());
        user.setDietaryPreference(userDTO.getDietaryPreference());
        userRepository.save(user);
        return UserDTO.fromEntity(user);
    }

    @Override
    public boolean deleteUserById(String id) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new UserNotFoundException("User Not Found with id : " + id));

        userRepository.delete(user);
        return true;
    }

    @Override
    public long getTotalUserCount() {
        return userRepository.count();
    }

    @Override
    public Map<SubscriptionPlan, Long> getActiveUserCountByPlan() {
        Aggregation aggregation = Aggregation.newAggregation(
                Aggregation.match(Criteria.where("status").is("ACTIVE")),
                Aggregation.group("plan").count().as("count"));

        AggregationResults<Document> results = mongoTemplate.aggregate(
                aggregation, "subscriptions", Document.class);

        Map<SubscriptionPlan, Long> counts = new HashMap<>();
        for (Document doc : results) {
            SubscriptionPlan plan = SubscriptionPlan.valueOf(doc.getString("_id"));
            Number countValue = doc.get("count", Number.class); // Get as Number
            counts.put(plan, countValue.longValue()); // Convert safely to long
        }

        return counts;
    }

}
