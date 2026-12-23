import { createContext, useContext, type ReactNode } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { api } from "./api/endpoints";
import { ApiError } from "./api/client";
import type { CurrentUser } from "./api/types";
import { clearDemoRuns } from "./lib/demoRuns";

type AuthState = {
  user: CurrentUser | null;
  loading: boolean;
  login: (u: string, p: string) => Promise<void>;
  logout: () => Promise<void>;
};

const Ctx = createContext<AuthState | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const qc = useQueryClient();
  const q = useQuery({
    queryKey: ["me"],
    queryFn: async () => {
      try {
        return await api.me();
      } catch (e) {
        if (e instanceof ApiError && e.status === 401) return null;
        throw e;
      }
    },
    retry: false,
    staleTime: Infinity,
  });

  // Forget data of the previous user but keep the "me" query the provider observes.
  const dropOtherQueries = () => {
    clearDemoRuns();
    qc.removeQueries({ predicate: (query) => query.queryKey[0] !== "me" });
  };

  const value: AuthState = {
    user: q.data ?? null,
    loading: q.isLoading,
    login: async (u, p) => {
      const me = await api.login(u, p);
      dropOtherQueries();
      qc.setQueryData(["me"], me);
    },
    logout: async () => {
      try {
        await api.logout();
      } finally {
        dropOtherQueries();
        qc.setQueryData(["me"], null);
      }
    },
  };
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}

export function useAuth(): AuthState {
  const v = useContext(Ctx);
  if (!v) throw new Error("AuthProvider missing");
  return v;
}
