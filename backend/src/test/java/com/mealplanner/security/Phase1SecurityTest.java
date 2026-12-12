package com.mealplanner.security;

import com.mealplanner.auth.JwtAuthenticationEntryPoint;
import com.mealplanner.auth.JwtAuthenticationFilter;
import com.mealplanner.auth.JwtProvider;
import com.mealplanner.auth.UserPrincipal;
import com.mealplanner.config.SecurityConfig;
import com.mealplanner.controller.AdminController;
import com.mealplanner.controller.AuthController;
import com.mealplanner.exceptions.GlobalExceptionHandler;
import com.mealplanner.model.FavoriteMeal;
import com.mealplanner.model.MealPlan;
import com.mealplanner.model.Role;
import com.mealplanner.model.User;
import com.mealplanner.repository.FavoriteMealRepository;
import com.mealplanner.repository.MealPlanRepository;
import com.mealplanner.repository.UserRepository;
import com.mealplanner.service.AuthService;
import com.mealplanner.service.UserService;
import com.mealplanner.service.impl.FavoriteMealServiceImpl;
import com.mealplanner.service.impl.MealPlannerServiceImpl;
import com.mealplanner.service.impl.OAuth2UserServiceImpl;
import com.mealplanner.service.impl.UserDetailsServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {AdminController.class, AuthController.class})
@Import({
        SecurityConfig.class,
        JwtAuthenticationFilter.class,
        JwtAuthenticationEntryPoint.class,
        JwtProvider.class,
        GlobalExceptionHandler.class,
        BCryptPasswordEncoder.class
})
@TestPropertySource(properties = {
        "frontend.url=http://localhost:5173",
        "jwt.secret=test-secret-key-that-is-at-least-32-bytes-long-12345",
        "jwt.expiration=86400000",
        "google.client-id=test-google-client-id"
})
class Phase1SecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtProvider jwtProvider;

    @MockitoBean
    private UserRepository userRepository;

    @MockitoBean
    private UserService userService;

    @MockitoBean
    private AuthService authService;

    @MockitoBean
    private UserDetailsServiceImpl userDetailsService;

    @MockitoBean
    private OAuth2UserServiceImpl oAuth2UserService;

    @MockitoBean
    private AuthenticationSuccessHandler oAuth2SuccessHandler;

    @MockitoBean
    private ClientRegistrationRepository clientRegistrationRepository;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void anonymousUserCanRegisterNewAccount() throws Exception {
        when(authService.register(any())).thenReturn("User Registered Successfully...");

        mockMvc.perform(post("/api/auth/v1/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Alice\",\"email\":\"alice@example.com\",\"password\":\"secret123\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void regularUserCannotAccessAdminCreateEndpoint() throws Exception {
        String token = mockJwtForUser("user-1", "regular@example.com", "ROLE_USER");

        mockMvc.perform(post("/api/admin/v1/create")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Hacker\",\"email\":\"h@example.com\",\"password\":\"secret123\",\"roles\":[\"ROLE_ADMIN\"]}"))
                .andExpect(status().isForbidden());

        verify(userService, never()).createUser(any());
    }

    @Test
    void adminCanAccessAdminCreateEndpoint() throws Exception {
        String token = mockJwtForUser("admin-1", "admin@example.com", "ROLE_ADMIN");
        when(userService.createUser(any())).thenReturn(true);

        mockMvc.perform(post("/api/admin/v1/create")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"NewUser\",\"email\":\"u@example.com\",\"password\":\"secret123\",\"roles\":[\"ROLE_USER\"]}"))
                .andExpect(status().isCreated());
    }

    private String mockJwtForUser(String id, String email, String role) {
        User u = new User();
        u.setId(id);
        u.setEmail(email);
        u.setRoles(List.of(role));
        when(userDetailsService.loadUserByUsername(email)).thenReturn(new UserPrincipal(u));
        return jwtProvider.generateToken(id, email, List.of(role));
    }

    @Test
    void malformedBearerTokenReturns401InsteadOf500() throws Exception {
        mockMvc.perform(get("/api/admin/v1/count")
                        .header("Authorization", "Bearer not-a-valid-jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void roleNormalizationSupportsBothFormsAndRejectsInvalid() {
        assertEquals(List.of("ROLE_USER"), Role.normalizeRoles(null));
        assertEquals(List.of("ROLE_USER", "ROLE_ADMIN"), Role.normalizeRoles(List.of("user", "ROLE_ADMIN", "USER")));
        assertThrows(IllegalArgumentException.class, () -> Role.normalizeRoles(List.of("SUPERUSER")));
    }

    @Test
    void mealPlanOwnershipBlocksIdorOnReadAndDelete() {
        MealPlanRepository repo = mock(MealPlanRepository.class);
        MealPlannerServiceImpl service = new MealPlannerServiceImpl(null, repo);

        MealPlan plan = new MealPlan();
        plan.setId("plan-1");
        plan.setUserId("owner-1");
        when(repo.findById("plan-1")).thenReturn(Optional.of(plan));

        setAuthenticatedUser("attacker-2", "ROLE_USER");
        assertThrows(AccessDeniedException.class, () -> service.getMealPlanById("plan-1"));
        assertThrows(AccessDeniedException.class, () -> service.deleteMealPlan("plan-1"));
        verify(repo, never()).delete(any());

        setAuthenticatedUser("owner-1", "ROLE_USER");
        assertEquals(plan, service.getMealPlanById("plan-1"));
        assertTrue(service.deleteMealPlan("plan-1"));
        verify(repo).delete(plan);
    }

    @Test
    void favoriteMealOwnershipBlocksIdorOnDelete() {
        FavoriteMealRepository repo = mock(FavoriteMealRepository.class);
        FavoriteMealServiceImpl service = new FavoriteMealServiceImpl(repo);

        FavoriteMeal fav = new FavoriteMeal();
        fav.setId("fav-1");
        fav.setUserId("owner-1");
        when(repo.findById("fav-1")).thenReturn(Optional.of(fav));

        assertThrows(AccessDeniedException.class, () -> service.deleteFavoriteMeal("attacker-2", "fav-1"));
        verify(repo, never()).deleteById(any());

        assertTrue(service.deleteFavoriteMeal("owner-1", "fav-1"));
        verify(repo).deleteById("fav-1");
    }

    @Test
    void globalExceptionHandlerPreservesResponseStatusAndAccessDenied() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        var denied = handler.handleAccessDenied(new AccessDeniedException("denied"));
        assertEquals(HttpStatus.FORBIDDEN, denied.getStatusCode());

        var rateLimited = handler.handleResponseStatus(
                new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Limit reached"));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, rateLimited.getStatusCode());
    }

    private void setAuthenticatedUser(String userId, String role) {
        User u = new User();
        u.setId(userId);
        u.setEmail(userId + "@example.com");
        u.setRoles(List.of(role));
        UserPrincipal principal = new UserPrincipal(u);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }
}
