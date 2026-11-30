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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
                .andExpect(jsonPath("$.customerEmail").value("customera@example.com"))
                .andExpect(jsonPath("$.customerName").value("Customer A"))
                .andReturn();

        Number orderIdNum = JsonPath.read(createResult.getResponse().getContentAsString(), "$.id");
        long orderId = orderIdNum.longValue();

        // Customer A sees their order via /orders/my -> 200 OK
        mockMvc.perform(get("/api/v1/orders/my")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(orderId))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(10))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.totalPages").value(1))
                .andExpect(jsonPath("$.first").value(true))
                .andExpect(jsonPath("$.last").value(true))
                // The envelope is ours; Spring's unstable PageImpl fields must not leak.
                .andExpect(jsonPath("$.pageable").doesNotExist())
                .andExpect(jsonPath("$.numberOfElements").doesNotExist());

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
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].customerEmail").value("customera@example.com"))
                .andExpect(jsonPath("$.size").value(10))
                .andExpect(jsonPath("$.pageable").doesNotExist());

        mockMvc.perform(patch("/api/v1/orders/{id}/confirm", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
    }

    @Test
    void shouldScopeIdempotencyKeyPerUserAndIgnoreClientSuppliedIdentity() throws Exception {
        Product product = saveProduct("USB-C Dock", new BigDecimal("199.00"), 10);
        String customerAToken = registerAndGetToken("buyera@example.com", "Buyer A");
        String customerBToken = registerAndGetToken("buyerb@example.com", "Buyer B");

        String sharedKey = "shared-idempotency-key-42";
        String payload = """
                {
                  "customerEmail": "attacker@example.com",
                  "customerName": "Attacker",
                  "shippingAddress": "1 Shared Street",
                  "items": [
                    { "productId": %d, "quantity": 1 }
                  ]
                }
                """.formatted(product.getId());

        // Customer A creates an order with the key; identity comes from the token,
        // not from the spoofed customerEmail/customerName in the body.
        MvcResult firstResult = mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken)
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.customerEmail").value("buyera@example.com"))
                .andExpect(jsonPath("$.customerName").value("Buyer A"))
                .andReturn();

        long customerAOrderId = orderIdOf(firstResult);

        // Customer B reuses the same key and payload: the key is scoped per user,
        // so B gets their own order instead of a replay of A's order.
        MvcResult secondResult = mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerBToken)
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.customerEmail").value("buyerb@example.com"))
                .andExpect(jsonPath("$.customerName").value("Buyer B"))
                .andReturn();

        long customerBOrderId = orderIdOf(secondResult);
        assertNotEquals(customerAOrderId, customerBOrderId);
        assertEquals(2, orderRepository.count());

        // Customer B still cannot read Customer A's order.
        mockMvc.perform(get("/api/v1/orders/{id}", customerAOrderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerBToken))
                .andExpect(status().isForbidden());

        // Customer A replaying their own key still gets their own order back.
        MvcResult replayResult = mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken)
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.customerEmail").value("buyera@example.com"))
                .andReturn();

        assertEquals(customerAOrderId, orderIdOf(replayResult));
        assertEquals(2, orderRepository.count());
    }

    @Test
    void shouldReturn409WhenCancellingAnAlreadyConfirmedOrder() throws Exception {
        Product product = saveProduct("Standing Desk", new BigDecimal("429.00"), 5);
        String customerToken = registerAndGetToken("cancel@example.com", "Cancel Customer");
        String adminToken = createAdminAndGetToken("confirming-admin@example.com", "Confirming Admin");

        long orderId = orderIdOf(mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "shippingAddress": "9 Cancel Road",
                                  "items": [
                                    { "productId": %d, "quantity": 1 }
                                  ]
                                }
                                """.formatted(product.getId())))
                .andExpect(status().isCreated())
                .andReturn());

        mockMvc.perform(patch("/api/v1/orders/{id}/confirm", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));

        // CONFIRMED -> CANCELLED is not a legal transition. It must be reported as a
        // domain conflict (409), not swallowed by the catch-all as a 500.
        mockMvc.perform(patch("/api/v1/orders/{id}/cancel", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("Invalid Order State"))
                .andExpect(jsonPath("$.detail").value("Only pending orders can be cancelled"));
    }

    @Test
    void shouldReturn400WhenOrderContainsTheSameProductTwice() throws Exception {
        Product product = saveProduct("Desk Lamp", new BigDecimal("79.00"), 5);
        String customerToken = registerAndGetToken("duplicate@example.com", "Duplicate Customer");

        // A repeated product ID is a malformed request, so it must be a 400 rather
        // than an unexpected internal error.
        mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "shippingAddress": "3 Duplicate Way",
                                  "items": [
                                    { "productId": %d, "quantity": 1 },
                                    { "productId": %d, "quantity": 2 }
                                  ]
                                }
                                """.formatted(product.getId(), product.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Bad Request"))
                .andExpect(jsonPath("$.detail").value("Duplicate product ID: " + product.getId()));

        assertEquals(0, orderRepository.count());
    }

    @Test
    void shouldReturn400WhenAnOrderItemFailsItsOwnValidation() throws Exception {
        Product product = saveProduct("Floor Lamp", new BigDecimal("59.00"), 5);
        String customerToken = registerAndGetToken("itemvalidation@example.com", "Item Validation Customer");

        // The @Valid cascade now sits on the item type rather than the list, so this
        // proves nested constraints are still evaluated after that move.
        mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "shippingAddress": "5 Cascade Way",
                                  "items": [
                                    { "productId": %d, "quantity": 0 }
                                  ]
                                }
                                """.formatted(product.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Bad Request"))
                .andExpect(jsonPath("$.errors['items[0].quantity']").value("Quantity must be greater than zero"));

        assertEquals(0, orderRepository.count());
    }

    @Test
    void shouldReturn400ForUnreadableBodiesAndInvalidPathVariables() throws Exception {
        String token = registerAndGetToken("malformed@example.com", "Malformed Customer");

        // Truncated JSON is the client's fault, so it must not reach the catch-all.
        mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{bad"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Bad Request"))
                .andExpect(jsonPath("$.detail").value("Malformed or unreadable request body"));

        // A non-numeric path variable cannot be converted to Long.
        mockMvc.perform(get("/api/v1/orders/abc")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Bad Request"))
                .andExpect(jsonPath("$.detail").value("Invalid value for parameter 'orderId'"));

        // An unknown URL is a missing route, not a server error.
        mockMvc.perform(get("/api/v1/does-not-exist")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.title").value("Not Found"));
    }

    private long orderIdOf(MvcResult result) throws Exception {
        Number orderId = JsonPath.read(result.getResponse().getContentAsString(), "$.id");
        return orderId.longValue();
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