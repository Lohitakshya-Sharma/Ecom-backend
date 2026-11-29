package com.ecommerce;

import com.ecommerce.entity.Inventory;
import com.ecommerce.entity.Product;
import com.ecommerce.entity.Role;
import com.ecommerce.entity.User;
import com.ecommerce.repository.OrderRepository;
import com.ecommerce.repository.ProductRepository;
import com.ecommerce.repository.UserRepository;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;


class AuthAndSecurityIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private WebApplicationContext webApplicationContext;

    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @BeforeEach
    void cleanDatabase() {
        this.mockMvc = MockMvcBuilders
                .webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();
        orderRepository.deleteAll();
        productRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void shouldRegisterLoginAndRejectDuplicateOrInvalidCredentials() throws Exception {
        String registerPayload = """
                {
                  "email": "alice@example.com",
                  "password": "Password123!",
                  "fullName": "Alice Johnson"
                }
                """;

        // 1. Register new customer -> 201 Created + Bearer JWT
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.email").value("alice@example.com"))
                .andExpect(jsonPath("$.role").value("CUSTOMER"));

        // 2. Duplicate registration -> 409 Conflict
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerPayload))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("Email Already Registered"));

        // 3. Valid login -> 200 OK + Bearer JWT
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "alice@example.com",
                                  "password": "Password123!"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty());

        // 4. Wrong password -> 401 Unauthorized
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "alice@example.com",
                                  "password": "WrongPassword!"
                                }
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.title").value("Invalid Credentials"));
    }

    @Test
    void shouldEnforceRoleBasedAccessControlOnProducts() throws Exception {
        String customerToken = registerAndGetToken("customer@example.com", "Customer User");
        String adminToken = createAdminAndGetToken("admin@example.com", "Admin User");

        String newProductJson = """
                {
                  "name": "Mechanical Keyboard",
                  "description": "Hot-swappable 75% keyboard",
                  "price": 149.99,
                  "active": true,
                  "stock": 25
                }
                """;

        // Public GET products -> 200 OK
        mockMvc.perform(get("/api/v1/products"))
                .andExpect(status().isOk());

        // Unauthenticated POST product -> 401 Unauthorized
        mockMvc.perform(post("/api/v1/products")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(newProductJson))
                .andExpect(status().isUnauthorized());

        // CUSTOMER POST product -> 403 Forbidden
        mockMvc.perform(post("/api/v1/products")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(newProductJson))
                .andExpect(status().isForbidden());

        // ADMIN POST product -> 201 Created
        mockMvc.perform(post("/api/v1/products")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(newProductJson))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Mechanical Keyboard"));
    }

    @Test
    void shouldEnforceOrderOwnershipAndAdminConfirmation() throws Exception {
        Product product = saveProduct("Wireless Mouse", new BigDecimal("59.99"), 15);
        String customerAToken = registerAndGetToken("customera@example.com", "Customer A");
        String customerBToken = registerAndGetToken("customerb@example.com", "Customer B");
        String adminToken = createAdminAndGetToken("admin@example.com", "Admin User");

        String orderPayload = """
                {
                  "customerEmail": "customera@example.com",
                  "customerName": "Customer A",
                  "shippingAddress": "101 Tech Park",
                  "items": [
                    { "productId": %d, "quantity": 2 }
                  ]
                }
                """.formatted(product.getId());

        // Customer A creates order -> 201 Created
        MvcResult createResult = mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken)
                        .header("Idempotency-Key", "sec-order-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderPayload))
                .andExpect(status().isCreated())
                .andReturn();

        Number orderIdNum = JsonPath.read(createResult.getResponse().getContentAsString(), "$.id");
        long orderId = orderIdNum.longValue();

        // Customer A sees their order via /orders/my -> 200 OK
        mockMvc.perform(get("/api/v1/orders/my")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(orderId));

        // Customer B cannot view or cancel Customer A's order -> 403 Forbidden
        mockMvc.perform(get("/api/v1/orders/{id}", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerBToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(patch("/api/v1/orders/{id}/cancel", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerBToken))
                .andExpect(status().isForbidden());

        // Customer cannot list all orders or confirm orders -> 403 Forbidden
        mockMvc.perform(get("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(patch("/api/v1/orders/{id}/confirm", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken))
                .andExpect(status().isForbidden());

        // Admin can list all orders and confirm Customer A's order -> 200 OK
        mockMvc.perform(get("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));

        mockMvc.perform(patch("/api/v1/orders/{id}/confirm", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
    }

    private String registerAndGetToken(String email, String fullName) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "Password123!",
                                  "fullName": "%s"
                                }
                                """.formatted(email, fullName)))
                .andExpect(status().isCreated())
                .andReturn();

        return JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
    }

    private String createAdminAndGetToken(String email, String fullName) throws Exception {
        userRepository.save(new User(
                email.toLowerCase(),
                passwordEncoder.encode("AdminPass123!"),
                fullName,
                Role.ADMIN
        ));

        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "AdminPass123!"
                                }
                                """.formatted(email)))
                .andExpect(status().isOk())
                .andReturn();

        return JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
    }

    private Product saveProduct(String name, BigDecimal price, int stock) {
        Inventory inventory = new Inventory();
        inventory.setStock(stock);

        Product product = new Product();
        product.setName(name);
        product.setDescription("Integration test item");
        product.setPrice(price);
        product.setActive(true);
        product.setInventory(inventory);
        return productRepository.save(product);
    }
}