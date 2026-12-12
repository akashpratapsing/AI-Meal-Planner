package com.mealplanner.service.impl;

import com.mealplanner.model.*;
import com.mealplanner.repository.SubscriptionRepository;
import com.mealplanner.service.SubscriptionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class SubscriptionServiceImpl implements SubscriptionService {

    private final SubscriptionRepository subscriptionRepository;

    @Override
    public Subscription createPendingSubscription(
            String userId,
            String email,
            SubscriptionPlan plan
    ) {
        getActiveSubscription(userId)
                .filter(s -> s.getPlan() == plan)
                .ifPresent(s -> {
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT,
                            "Subscription already active for this plan"
                    );
                });

        Subscription sub = new Subscription();
        sub.setUserId(userId);
        sub.setUserEmail(email);
        sub.setPlan(plan);
        sub.setStatus(SubscriptionStatus.PENDING);
        sub.setCreatedAt(LocalDateTime.now());
        sub.setUpdatedAt(LocalDateTime.now());

        return subscriptionRepository.save(sub);
    }

    @Override
    public void activateSubscription(String subscriptionId) {

        Subscription sub = subscriptionRepository.findById(subscriptionId)
                .orElseThrow(() -> new IllegalArgumentException("Subscription not found"));

        if (sub.getStatus() == SubscriptionStatus.ACTIVE) return;

        LocalDateTime now = LocalDateTime.now();

        // Deactivate any previously active subscriptions for this user before activating the new one
        List<Subscription> existingActive = subscriptionRepository
                .findAllByUserIdAndStatusOrderByUpdatedAtDesc(sub.getUserId(), SubscriptionStatus.ACTIVE);
        for (Subscription active : existingActive) {
            if (!active.getId().equals(sub.getId())) {
                active.setStatus(SubscriptionStatus.CANCELLED);
                active.setUpdatedAt(now);
                subscriptionRepository.save(active);
            }
        }

        sub.setStatus(SubscriptionStatus.ACTIVE);

        if (sub.getStartDate() == null) {
            sub.setStartDate(now);
        }

        LocalDateTime base = sub.getEndDate() != null && sub.getEndDate().isAfter(now)
                ? sub.getEndDate()
                : now;

        sub.setEndDate(base.plusMonths(1));
        sub.setGraceUntil(sub.getEndDate().plusDays(3));
        sub.setUpdatedAt(now);

        subscriptionRepository.save(sub);
        log.info("Subscription activated: {}", sub.getId());
    }

    @Override
    public void cancelSubscription(String subscriptionId) {
        if (subscriptionId == null || subscriptionId.isBlank()) {
            return;
        }
        subscriptionRepository.findById(subscriptionId).ifPresent(sub -> {
            if (sub.getStatus() == SubscriptionStatus.CANCELLED
                    || sub.getStatus() == SubscriptionStatus.EXPIRED) {
                return;
            }
            sub.setStatus(SubscriptionStatus.CANCELLED);
            sub.setUpdatedAt(LocalDateTime.now());
            subscriptionRepository.save(sub);
            log.info("Subscription cancelled: {}", sub.getId());
        });
    }

    @Override
    public Optional<Subscription> getActiveSubscription(String userId) {
        LocalDateTime now = LocalDateTime.now();
        return subscriptionRepository
                .findAllByUserIdAndStatusOrderByUpdatedAtDesc(userId, SubscriptionStatus.ACTIVE)
                .stream()
                .filter(sub -> isCurrentlyValid(sub, now))
                .findFirst();
    }

    @Override
    public SubscriptionPlan getActivePlan(String userId) {
        return getActiveSubscription(userId)
                .map(Subscription::getPlan)
                .orElse(SubscriptionPlan.FREE);
    }

    @Override
    public boolean hasActiveSubscription(String userId) {
        return getActiveSubscription(userId).isPresent();
    }

    private boolean isCurrentlyValid(Subscription sub, LocalDateTime now) {
        return (sub.getEndDate() != null && sub.getEndDate().isAfter(now))
                || (sub.getGraceUntil() != null && sub.getGraceUntil().isAfter(now));
    }
}


