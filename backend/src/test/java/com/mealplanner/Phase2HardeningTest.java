package com.mealplanner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.genai.Client;
import com.google.genai.Models;
import com.google.genai.types.GenerateContentConfig;
import com.google.genai.types.GenerateContentResponse;
import com.mealplanner.auth.UserPrincipal;
import com.mealplanner.config.CacheConfig;
import com.mealplanner.config.PlanFeatureConfig;
import com.mealplanner.controller.MeController;
import com.mealplanner.dto.MealApiResponse;
import com.mealplanner.dto.MealPlanRequestDTO;
import com.mealplanner.model.*;
import com.mealplanner.repository.FeatureUsageRepository;
import com.mealplanner.repository.MealPlanRepository;
import com.mealplanner.repository.PaymentTransactionRepository;
import com.mealplanner.repository.SubscriptionRepository;
import com.mealplanner.repository.WebhookEventRepository;
import com.mealplanner.service.SubscriptionService;
import com.mealplanner.service.impl.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class Phase2HardeningTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void expiredActiveSubscriptionFallsBackToFreeAcrossServices() {
        SubscriptionRepository subRepo = mock(SubscriptionRepository.class);
        SubscriptionServiceImpl subService = new SubscriptionServiceImpl(subRepo);

        Subscription expiredSub = new Subscription();
        expiredSub.setId("sub-expired");
        expiredSub.setUserId("u1");
        expiredSub.setPlan(SubscriptionPlan.PRO);
        expiredSub.setStatus(SubscriptionStatus.ACTIVE);
        expiredSub.setEndDate(LocalDateTime.now().minusDays(5));
        expiredSub.setGraceUntil(LocalDateTime.now().minusDays(2));

        when(subRepo.findAllByUserIdAndStatusOrderByUpdatedAtDesc("u1", SubscriptionStatus.ACTIVE))
                .thenReturn(List.of(expiredSub));

        assertEquals(SubscriptionPlan.FREE, subService.getActivePlan("u1"));
        assertFalse(subService.hasActiveSubscription("u1"));

        SubscriptionAccessService accessService = new SubscriptionAccessService(subService, new PlanFeatureConfig());
        assertFalse(accessService.hasFeature("u1", Feature.BROWSE_MEALS));
        assertTrue(accessService.hasFeature("u1", Feature.CREATE_MEAL_PLAN));

        FeatureUsageRepository usageRepo = mock(FeatureUsageRepository.class);
        FeatureUsage exhausted = new FeatureUsage();
        exhausted.setCount(3);
        when(usageRepo.findByUserIdAndFeatureAndUsageMonth(eq("u1"), eq(Feature.CREATE_MEAL_PLAN), anyString()))
                .thenReturn(Optional.of(exhausted));

        FeatureUsageService usageService = new FeatureUsageService(usageRepo, subService);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> usageService.checkAndConsume("u1", Feature.CREATE_MEAL_PLAN));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex.getStatusCode());

        MeController meController = new MeController(subService, new PlanFeatureConfig(), usageRepo);
        User user = new User();
        user.setId("u1");
        user.setEmail("u1@example.com");
        user.setRoles(List.of("ROLE_USER"));
        Set<Feature> features = meController.myFeatures(new UserPrincipal(user));
        assertFalse(features.contains(Feature.BROWSE_MEALS));
    }

    @Test
    void subscriptionWithinGracePeriodStillRetainsProAccess() {
        SubscriptionRepository subRepo = mock(SubscriptionRepository.class);
        SubscriptionServiceImpl subService = new SubscriptionServiceImpl(subRepo);

        Subscription graceSub = new Subscription();
        graceSub.setId("sub-grace");
        graceSub.setUserId("u2");
        graceSub.setPlan(SubscriptionPlan.PRO);
        graceSub.setStatus(SubscriptionStatus.ACTIVE);
        graceSub.setEndDate(LocalDateTime.now().minusDays(1));
        graceSub.setGraceUntil(LocalDateTime.now().plusDays(2));

        when(subRepo.findAllByUserIdAndStatusOrderByUpdatedAtDesc("u2", SubscriptionStatus.ACTIVE))
                .thenReturn(List.of(graceSub));

        assertEquals(SubscriptionPlan.PRO, subService.getActivePlan("u2"));
        assertTrue(subService.hasActiveSubscription("u2"));
    }

    @Test
    void activatingSubscriptionCancelsPreviousActiveSubscriptions() {
        SubscriptionRepository subRepo = mock(SubscriptionRepository.class);
        SubscriptionServiceImpl subService = new SubscriptionServiceImpl(subRepo);

        Subscription oldActive = new Subscription();
        oldActive.setId("sub-old");
        oldActive.setUserId("u1");
        oldActive.setStatus(SubscriptionStatus.ACTIVE);

        Subscription pending = new Subscription();
        pending.setId("sub-new");
        pending.setUserId("u1");
        pending.setPlan(SubscriptionPlan.PRO);
        pending.setStatus(SubscriptionStatus.PENDING);

        when(subRepo.findById("sub-new")).thenReturn(Optional.of(pending));
        when(subRepo.findAllByUserIdAndStatusOrderByUpdatedAtDesc("u1", SubscriptionStatus.ACTIVE))
                .thenReturn(List.of(oldActive));

        subService.activateSubscription("sub-new");

        assertEquals(SubscriptionStatus.CANCELLED, oldActive.getStatus());
        assertEquals(SubscriptionStatus.ACTIVE, pending.getStatus());
        assertNotNull(pending.getEndDate());
        assertNotNull(pending.getGraceUntil());
        verify(subRepo).save(oldActive);
        verify(subRepo).save(pending);
    }

    @Test
    void webhookRefundedCancelsSubscriptionAndIgnoresFailedAfterCapture() throws Exception {
        WebhookEventRepository eventRepo = mock(WebhookEventRepository.class);
        PaymentTransactionRepository paymentRepo = mock(PaymentTransactionRepository.class);
        SubscriptionService subService = mock(SubscriptionService.class);

        RazorpayWebhookServiceImpl service = new RazorpayWebhookServiceImpl(eventRepo, paymentRepo, subService);
        Field secretField = RazorpayWebhookServiceImpl.class.getDeclaredField("webhookSecret");
        secretField.setAccessible(true);
        String secret = "test-webhook-secret";
        secretField.set(service, secret);

        PaymentTransaction txn = new PaymentTransaction();
        txn.setRazorpayOrderId("order_123");
        txn.setSubscriptionId("sub_123");
        txn.setStatus(PaymentStatus.CAPTURED);
        when(paymentRepo.findByRazorpayOrderId("order_123")).thenReturn(Optional.of(txn));

        String failedPayload = "{\"event\":\"payment.failed\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_1\",\"order_id\":\"order_123\"}}}}";
        service.handleWebhook(failedPayload, hmacSha256(failedPayload, secret), "evt_failed_1");
        assertEquals(PaymentStatus.CAPTURED, txn.getStatus());

        String refundPayload = "{\"event\":\"payment.refunded\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_1\",\"order_id\":\"order_123\"}}}}";
        service.handleWebhook(refundPayload, hmacSha256(refundPayload, secret), "evt_refund_1");
        assertEquals(PaymentStatus.REFUNDED, txn.getStatus());
        verify(subService).cancelSubscription("sub_123");
    }

    @Test
    void geminiPromptPassesRawPromptWithWeeklyInrBudgetAndHandlesEmptyResponse() throws Exception {
        Client mockClient = mock(Client.class);
        Models mockModels = mock(Models.class);
        Field modelsField = Client.class.getDeclaredField("models");
        modelsField.setAccessible(true);
        modelsField.set(mockClient, mockModels);

        GenerateContentResponse mockResponse = mock(GenerateContentResponse.class);
        when(mockResponse.text()).thenReturn("""
                ```json
                {
                  "meals": [
                    {"name": "Monday", "time": "breakfast", "items": ["Poha"], "calories": 350, "protein": 10, "carbs": 55, "fats": 8}
                  ],
                  "healthGoal": "Weight Loss",
                  "generatedDate": "2026-12-02"
                }
                ```
                """);
        when(mockModels.generateContent(eq("gemini-2.5-flash"), anyString(), isNull()))
                .thenReturn(mockResponse);

        User user = new User();
        user.setId("u1");
        user.setEmail("u1@example.com");
        user.setRoles(List.of("ROLE_USER"));
        UserPrincipal principal = new UserPrincipal(user);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));

        MealPlannerServiceImpl planner = new MealPlannerServiceImpl(mockClient, mock(MealPlanRepository.class));
        MealPlanRequestDTO req = new MealPlanRequestDTO();
        req.setAge(28);
        req.setSex("Male");
        req.setWeight(72);
        req.setHeight(175);
        req.setHealthGoal("Weight Loss");
        req.setActivityLevel("Moderately Active");
        req.setTargetCalories(2000);
        req.setTargetProtein(140);
        req.setTargetCarbs(200);
        req.setTargetFats(60);
        req.setDietType("Vegetarian");
        req.setMealsPerDay(3);
        req.setMaxPrepTime(30);
        req.setBudget(1500);

        MealPlan plan = planner.generateMealPlan(req);
        assertEquals("u1", plan.getUserId());
        assertEquals(1, plan.getMeals().size());

        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(mockModels).generateContent(eq("gemini-2.5-flash"), promptCaptor.capture(), (GenerateContentConfig) isNull());
        String sentPrompt = promptCaptor.getValue();
        assertFalse(sentPrompt.startsWith("{prompt="));
        assertTrue(sentPrompt.contains("Budget: ₹1500.0 per week."));

        when(mockResponse.text()).thenReturn("   ");
        ResponseStatusException badGateway = assertThrows(ResponseStatusException.class,
                () -> planner.generateMealPlan(req));
        assertEquals(HttpStatus.BAD_GATEWAY, badGateway.getStatusCode());
    }

    @Test
    void mealDbPreserves404ValidatesInputsAndUsesSpringCache() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        ObjectMapper mapper = new ObjectMapper();
        MealDBService mealDB = new MealDBService(restTemplate, mapper, "https://themealdb.test/api/");

        MealApiResponse emptyResp = new MealApiResponse();
        emptyResp.setMeals(null);
        when(restTemplate.getForObject("https://themealdb.test/api/lookup.php?i=99999", MealApiResponse.class))
                .thenReturn(emptyResp);

        ResponseStatusException notFound = assertThrows(ResponseStatusException.class,
                () -> mealDB.getMealDetails("99999"));
        assertEquals(HttpStatus.NOT_FOUND, notFound.getStatusCode());

        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> mealDB.searchByLetter("")).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> mealDB.searchByLetter("ab")).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> mealDB.searchByName("   ")).getStatusCode());

        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            RestTemplate cachedRest = mock(RestTemplate.class);
            when(cachedRest.getForObject(contains("filter.php?c=Seafood"), eq(com.fasterxml.jackson.databind.JsonNode.class)))
                    .thenReturn(mapper.createObjectNode());

            ctx.registerBean(RestTemplate.class, () -> cachedRest);
            ctx.registerBean(ObjectMapper.class, () -> mapper);
            ctx.registerBean(MealDBService.class, () -> new MealDBService(cachedRest, mapper, "https://themealdb.test/api/"));
            ctx.register(CacheConfig.class);
            ctx.refresh();

            assertNotNull(ctx.getBean(CacheManager.class));
            MealDBService cachedService = ctx.getBean(MealDBService.class);
            cachedService.searchByCategory("Seafood");
            cachedService.searchByCategory("Seafood");

            verify(cachedRest, times(1))
                    .getForObject(contains("filter.php?c=Seafood"), eq(com.fasterxml.jackson.databind.JsonNode.class));
        }
    }

    private String hmacSha256(String payload, String secret) throws Exception {
        Mac sha256 = Mac.getInstance("HmacSHA256");
        sha256.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] hash = sha256.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }
}
