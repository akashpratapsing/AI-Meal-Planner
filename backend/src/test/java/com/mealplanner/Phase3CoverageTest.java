package com.mealplanner;

import com.mealplanner.auth.JwtProvider;
import com.mealplanner.auth.UserPrincipal;
import com.mealplanner.config.PlanFeatureConfig;
import com.mealplanner.controller.MealDBController;
import com.mealplanner.controller.MealPlannerController;
import com.mealplanner.controller.RazorpayWebhookController;
import com.mealplanner.dto.ChangePasswordRequest;
import com.mealplanner.dto.PaymentOrderResponse;
import com.mealplanner.dto.RegisterRequest;
import com.mealplanner.exceptions.GlobalExceptionHandler;
import com.mealplanner.model.*;
import com.mealplanner.repository.*;
import com.mealplanner.service.MealPlannerService;
import com.mealplanner.service.PaymentWebhookService;
import com.mealplanner.service.SubscriptionService;
import com.mealplanner.service.impl.*;
import com.razorpay.Order;
import com.razorpay.OrderClient;
import com.razorpay.RazorpayClient;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class Phase3CoverageTest {

    private UserPrincipal buildPrincipal(String id) {
        User u = new User();
        u.setId(id);
        u.setEmail(id + "@example.com");
        u.setRoles(List.of("ROLE_USER"));
        return new UserPrincipal(u);
    }

    private HandlerMethodArgumentResolver fixedPrincipalResolver(UserPrincipal principal) {
        return new HandlerMethodArgumentResolver() {
            @Override
            public boolean supportsParameter(MethodParameter parameter) {
                return UserPrincipal.class.isAssignableFrom(parameter.getParameterType());
            }

            @Override
            public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
                                          NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
                return principal;
            }
        };
    }

    @AfterEach
    void cleanup() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    @Test
    void paymentOrderRejectsFreePlanAndCreatesRazorpayOrderForPro() throws Exception {
        RazorpayClient razorpayClient = mock(RazorpayClient.class);
        OrderClient orderClient = mock(OrderClient.class);
        razorpayClient.orders = orderClient;

        SubscriptionService subService = mock(SubscriptionService.class);
        PaymentTransactionRepository paymentRepo = mock(PaymentTransactionRepository.class);

        PaymentOrderServiceImpl service = new PaymentOrderServiceImpl(razorpayClient, subService, paymentRepo);
        Field keyField = PaymentOrderServiceImpl.class.getDeclaredField("razorpayKeyId");
        keyField.setAccessible(true);
        keyField.set(service, "rzp_test_123");

        assertThrows(IllegalArgumentException.class,
                () -> service.createOrder("u1", "u1@example.com", SubscriptionPlan.FREE));
        verifyNoInteractions(orderClient);

        Subscription pending = new Subscription();
        pending.setId("sub_abc");
        when(subService.createPendingSubscription("u1", "u1@example.com", SubscriptionPlan.PRO))
                .thenReturn(pending);

        Order order = new Order(new JSONObject().put("id", "order_rzp_1"));
        when(orderClient.create(any(JSONObject.class))).thenReturn(order);

        PaymentOrderResponse resp = service.createOrder("u1", "u1@example.com", SubscriptionPlan.PRO);
        assertEquals("order_rzp_1", resp.getRazorpayOrderId());
        assertEquals(49900, resp.getAmount());
        assertEquals("INR", resp.getCurrency());
        assertEquals("rzp_test_123", resp.getKeyId());
        verify(paymentRepo).save(argThat(txn ->
                "order_rzp_1".equals(txn.getRazorpayOrderId())
                        && "sub_abc".equals(txn.getSubscriptionId())
                        && txn.getStatus() == PaymentStatus.CREATED
                        && txn.getAmount() == 499.0));
    }

    @Test
    void webhookCapturesOnceIsIdempotentAndRejectsInvalidSignature() throws Exception {
        WebhookEventRepository eventRepo = mock(WebhookEventRepository.class);
        PaymentTransactionRepository paymentRepo = mock(PaymentTransactionRepository.class);
        SubscriptionService subService = mock(SubscriptionService.class);

        RazorpayWebhookServiceImpl service = new RazorpayWebhookServiceImpl(eventRepo, paymentRepo, subService);
        Field secretField = RazorpayWebhookServiceImpl.class.getDeclaredField("webhookSecret");
        secretField.setAccessible(true);
        String secret = "secret_xyz";
        secretField.set(service, secret);

        String payload = "{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_99\",\"order_id\":\"ord_99\"}}}}";

        assertThrows(SecurityException.class,
                () -> service.handleWebhook(payload, "invalid_sig", "evt_bad"));
        verifyNoInteractions(paymentRepo, subService);

        PaymentTransaction txn = new PaymentTransaction();
        txn.setRazorpayOrderId("ord_99");
        txn.setSubscriptionId("sub_99");
        txn.setStatus(PaymentStatus.CREATED);
        when(paymentRepo.findByRazorpayOrderId("ord_99")).thenReturn(Optional.of(txn));
        when(eventRepo.existsById("evt_99")).thenReturn(false).thenReturn(true);

        String sig = hmacSha256(payload, secret);
        service.handleWebhook(payload, sig, "evt_99");

        assertEquals(PaymentStatus.CAPTURED, txn.getStatus());
        assertEquals("pay_99", txn.getRazorpayPaymentId());
        verify(subService, times(1)).activateSubscription("sub_99");
        verify(eventRepo, times(1)).save(argThat(evt -> "evt_99".equals(evt.getId())));

        // Duplicate delivery with same eventId must be ignored
        service.handleWebhook(payload, sig, "evt_99");
        verify(subService, times(1)).activateSubscription("sub_99");
    }

    @Test
    void webhookControllerReturns401OnBadSignatureAnd200WhenValid() throws Exception {
        PaymentWebhookService webhookService = mock(PaymentWebhookService.class);
        doThrow(new SecurityException("Invalid webhook signature"))
                .when(webhookService).handleWebhook("{}", "bad", "e1");

        MockMvc mvc = MockMvcBuilders.standaloneSetup(new RazorpayWebhookController(webhookService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mvc.perform(post("/api/webhooks/razorpay")
                        .content("{}")
                        .header("X-Razorpay-Signature", "bad")
                        .header("X-Razorpay-Event-Id", "e1"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Invalid webhook signature"));

        mvc.perform(post("/api/webhooks/razorpay")
                        .content("{}")
                        .header("X-Razorpay-Signature", "good")
                        .header("X-Razorpay-Event-Id", "e2"))
                .andExpect(status().isOk())
                .andExpect(content().string("OK"));
    }

    @Test
    void authServiceRejectsDuplicateEmailOauthPasswordChangeAndUpdatesValidPassword() {
        UserRepository userRepo = mock(UserRepository.class);
        AuthenticationManager authManager = mock(AuthenticationManager.class);
        PasswordEncoder encoder = new BCryptPasswordEncoder();
        JwtProvider jwtProvider = mock(JwtProvider.class);

        AuthServiceImpl authService = new AuthServiceImpl(userRepo, authManager, encoder, jwtProvider);

        RegisterRequest dupReq = new RegisterRequest();
        dupReq.setName("Alice");
        dupReq.setEmail("alice@example.com");
        dupReq.setPassword("password123");
        when(userRepo.findByEmail("alice@example.com")).thenReturn(Optional.of(new User()));

        ResponseStatusException conflict = assertThrows(ResponseStatusException.class,
                () -> authService.register(dupReq));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());

        // OAuth-only user (password == null)
        User oauthUser = new User();
        oauthUser.setEmail("oauth@example.com");
        oauthUser.setPassword(null);
        when(userRepo.findByEmail("oauth@example.com")).thenReturn(Optional.of(oauthUser));

        ChangePasswordRequest cpReq = new ChangePasswordRequest();
        cpReq.setCurrentPassword("oldpass123");
        cpReq.setNewPassword("newpass123");
        ResponseStatusException oauthEx = assertThrows(ResponseStatusException.class,
                () -> authService.changePassword("oauth@example.com", cpReq));
        assertEquals(HttpStatus.BAD_REQUEST, oauthEx.getStatusCode());

        // Local user wrong + valid password
        User localUser = new User();
        localUser.setEmail("local@example.com");
        localUser.setPassword(encoder.encode("correctPass"));
        when(userRepo.findByEmail("local@example.com")).thenReturn(Optional.of(localUser));

        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> authService.changePassword("local@example.com", cpReq)).getStatusCode());

        cpReq.setCurrentPassword("correctPass");
        authService.changePassword("local@example.com", cpReq);
        assertTrue(encoder.matches("newpass123", localUser.getPassword()));
        verify(userRepo).save(localUser);
    }

    @Test
    void mealControllersEnforceProFeatureGatingAndFreeUsageLimits() throws Exception {
        MealDBService mealDB = mock(MealDBService.class);
        SubscriptionService freeSubService = mock(SubscriptionService.class);
        when(freeSubService.getActivePlan("u-free")).thenReturn(SubscriptionPlan.FREE);

        SubscriptionAccessService accessService = new SubscriptionAccessService(freeSubService, new PlanFeatureConfig());
        FeatureUsageRepository usageRepo = mock(FeatureUsageRepository.class);

        FeatureUsage dailyExhausted = new FeatureUsage();
        dailyExhausted.setCount(2);
        when(usageRepo.findByUserIdAndFeatureAndUsageDate(eq("u-free"), eq(Feature.RANDOM_MEAL), any()))
                .thenReturn(Optional.of(dailyExhausted));

        FeatureUsage monthlyExhausted = new FeatureUsage();
        monthlyExhausted.setCount(3);
        when(usageRepo.findByUserIdAndFeatureAndUsageMonth(eq("u-free"), eq(Feature.CREATE_MEAL_PLAN), any()))
                .thenReturn(Optional.of(monthlyExhausted));

        FeatureUsageService usageService = new FeatureUsageService(usageRepo, freeSubService);
        MealPlannerService plannerService = mock(MealPlannerService.class);

        MockMvc mealDbMvc = MockMvcBuilders
                .standaloneSetup(new MealDBController(mealDB, accessService, usageService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(fixedPrincipalResolver(buildPrincipal("u-free")))
                .build();

        mealDbMvc.perform(get("/api/meals/browse").param("type", "category").param("value", "Seafood"))
                .andExpect(status().isForbidden());

        mealDbMvc.perform(get("/api/meals/random"))
                .andExpect(status().isTooManyRequests());

        MockMvc plannerMvc = MockMvcBuilders
                .standaloneSetup(new MealPlannerController(plannerService, accessService, usageService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(fixedPrincipalResolver(buildPrincipal("u-free")))
                .build();

        plannerMvc.perform(post("/api/mealplans/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dietType\":\"Vegetarian\"}"))
                .andExpect(status().isTooManyRequests());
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
