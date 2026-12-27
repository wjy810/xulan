export interface SessionUser {
  id: number;
  tenantCode: string;
  tenantName: string;
  tenantTimezone?: string;
  employeeNo: string;
  name: string;
  department: string;
  roles: string[];
  permissions: string[];
  timezone: string;
  language: string;
  csrf: string;
}

export interface LoginPayload {
  tenantCode: string;
  employeeNo: string;
  password: string;
}

export interface ActivatePayload {
  tenantCode: string;
  employeeNo: string;
  token: string;
  password: string;
}

export interface ProfileUpdatePayload {
  timezone: string;
  oldPassword?: string;
  password?: string;
}

export interface TenantSettings {
  name: string;
  timezone: string;
  languages: string[];
  contact: string;
}
