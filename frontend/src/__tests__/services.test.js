import test, { beforeEach } from "node:test";
import assert from "node:assert/strict";

// Minimal browser globals so axios.js & tokenUtils.js run cleanly in Node
const storage = new Map();
globalThis.localStorage = {
  getItem: (k) => (storage.has(k) ? storage.get(k) : null),
  setItem: (k, v) => storage.set(k, String(v)),
  removeItem: (k) => storage.delete(k),
  clear: () => storage.clear(),
};
globalThis.window = {
  location: { pathname: "/dashboard", href: "http://localhost/dashboard" },
};

const { storeToken, getToken, clearToken } = await import("../utils/tokenUtils.js");
const { default: api } = await import("../services/axios.js");
const { loginUser, registerUser } = await import("../services/authService.js");
const { browseMeals, getRandomMeal } = await import("../services/mealDBService.js");
const { createOrder } = await import("../services/paymentService.js");
const { createUser, updateUserRoles } = await import("../services/adminService.js");

let lastRequest = null;

beforeEach(() => {
  storage.clear();
  globalThis.window.location = { pathname: "/dashboard", href: "http://localhost/dashboard" };
  lastRequest = null;
  api.defaults.adapter = async (config) => {
    lastRequest = config;
    return {
      data: { ok: true, meals: [{ idMeal: "52772", strMeal: "Teriyaki Chicken" }] },
      status: 200,
      statusText: "OK",
      headers: {},
      config,
    };
  };
});

test("tokenUtils stores, reads, and clears JWT tokens", () => {
  assert.equal(getToken(), null);
  storeToken("jwt-123");
  assert.equal(getToken(), "jwt-123");
  clearToken();
  assert.equal(getToken(), null);
});

test("axios attaches Bearer token automatically when present", async () => {
  storeToken("secret-token");
  await loginUser({ email: "a@b.com", password: "secret" });
  assert.equal(lastRequest.url, "/auth/v1/login");
  assert.equal(lastRequest.method, "post");
  assert.equal(lastRequest.headers.Authorization, "Bearer secret-token");
});

test("axios 401 response clears storage and redirects to /auth without looping", async () => {
  storeToken("expired");
  globalThis.localStorage.setItem("user", JSON.stringify({ email: "a@b.com" }));

  api.defaults.adapter = async (config) => {
    const error = new Error("Unauthorized");
    error.config = config;
    error.response = { status: 401, data: { message: "Unauthorized" } };
    throw error;
  };

  await assert.rejects(() => getRandomMeal());
  assert.equal(getToken(), null);
  assert.equal(globalThis.localStorage.getItem("user"), null);
  assert.equal(globalThis.window.location.href, "/auth");

  // Guard: already on /auth should not reset window.location.href
  globalThis.window.location = { pathname: "/auth", href: "http://localhost/auth" };
  await assert.rejects(() => getRandomMeal());
  assert.equal(globalThis.window.location.href, "http://localhost/auth");
});

test("service wrappers target expected backend routes and unwrap errors", async () => {
  await registerUser({ name: "Alice", email: "alice@example.com", password: "password123" });
  assert.equal(lastRequest.url, "/auth/v1/register");

  const meals = await browseMeals("category", "Chicken & Rice");
  assert.equal(lastRequest.url, "/meals/browse?type=category&value=Chicken%20%26%20Rice");
  assert.equal(meals.length, 1);

  await createOrder("PRO");
  assert.equal(lastRequest.url, "/payments/create-order");

  await updateUserRoles("u-1", ["ROLE_ADMIN"]);
  assert.equal(lastRequest.url, "/admin/v1/users/u-1/roles");
  assert.equal(lastRequest.method, "put");

  api.defaults.adapter = async (config) => {
    const error = new Error("Conflict");
    error.config = config;
    error.response = { status: 409, data: { message: "Email already exists" } };
    throw error;
  };
  await assert.rejects(() => createUser({ email: "dup@example.com" }), /Email already exists/);
});
