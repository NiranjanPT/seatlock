import type { Role } from '../auth/jwt';
import { useAuthStore } from '../auth/authStore';
import { api } from './client';

export interface LoginInput {
  email: string;
  password: string;
}

export interface RegisterInput extends LoginInput {
  name: string;
}

/** GET /users/me: the profile, read from auth's database (fresher than the token's claims). */
export interface UserProfile {
  id: string;
  name: string;
  email: string;
  role: Role;
  createdAt: string;
}

/** Browser-mode token answer: the refresh token is in the HttpOnly cookie, not here. */
interface WebTokenResponse {
  accessToken: string;
  tokenType: 'Bearer';
  expiresIn: number;
  refreshExpiresIn: number;
}

export async function login(input: LoginInput): Promise<void> {
  const { data } = await api.post<WebTokenResponse>('/auth/login', input);
  useAuthStore.getState().setSession(data.accessToken);
}

export async function register(input: RegisterInput): Promise<UserProfile> {
  const { data } = await api.post<UserProfile>('/auth/register', input);
  return data;
}

/** Revokes the session server-side and deletes the cookie (Set-Cookie Max-Age=0). */
export async function logoutRequest(): Promise<void> {
  await api.post('/auth/logout');
}

export async function fetchMe(): Promise<UserProfile> {
  const { data } = await api.get<UserProfile>('/users/me');
  return data;
}
