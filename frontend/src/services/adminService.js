import api from "./axios.js";

/**
 * Update user roles
 * @param {string} userId
 * @param {string[]} roles
 */
export const updateUserRoles = (userId, roles) => {
  return api.put(`/admin/v1/users/${userId}/roles`, roles);
};

/**
 * Export logs and automatically trigger download
 * @param {Object} filters
 * @param {string} [filters.email]
 * @param {string} [filters.username]
 * @param {string} [filters.role]
 * @param {string} [filters.method]
 * @param {string} [filters.endpoint]
 * @param {string} [filters.from] - ISO datetime format
 * @param {string} [filters.to]   - ISO datetime format
 * @param {string} [filters.format] - "csv" (default) or "excel"
 */
export const exportLogs = async (filters = {}) => {
  const response = await api.get(`/admin/v1/logs/export`, {
    params: filters,
    responseType: "blob",
  });

  // Determine file name based on format
  const fileName = filters.format === "excel" ? "audit_logs.xlsx" : "audit_logs.csv";

  // Create download link
  const url = window.URL.createObjectURL(new Blob([response.data]));
  const link = document.createElement("a");
  link.href = url;
  link.setAttribute("download", fileName);
  document.body.appendChild(link);
  link.click();
  link.remove();
};

/**
 * Get total user count
 */
export const getTotalUserCount = () => {
  return api.get(`/admin/v1/count`);
};

/**
 * Get active user count by subscription plan
 */
export const getActiveUserCountByPlan = () => {
  return api.get(`/admin/v1/count-by-plan`);
};

/**
 * Create a new user
 * @param {Object} userData
 */
export const createUser = async (userData) => {
  try {
    const response = await api.post(`/admin/v1/create`, userData);
    return response.data; // message string like "✅ User created successfully"
  } catch (error) {
    if (error.response) {
      const msg = error.response.data?.message || error.response.data || "Failed to create user";
      throw new Error(typeof msg === "string" ? msg : "Failed to create user");
    } else {
      throw new Error("Network error");
    }
  }
};

