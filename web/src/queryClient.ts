import { MutationCache, QueryCache, QueryClient } from "@tanstack/react-query";
import { ApiError } from "./api/client";
import { clearDemoRuns } from "./lib/demoRuns";

/** The session ended on the server: forget the user and the data; RequireAuth then sends to /login. */
function onSessionExpired(client: QueryClient) {
  clearDemoRuns();
  client.removeQueries({ predicate: (q) => q.queryKey[0] !== "me" });
  client.setQueryData(["me"], null);
}

export function makeQueryClient(): QueryClient {
  const handle = (e: unknown) => {
    if (e instanceof ApiError && e.status === 401) onSessionExpired(client);
  };
  const client: QueryClient = new QueryClient({
    queryCache: new QueryCache({ onError: handle }),
    mutationCache: new MutationCache({ onError: handle }),
    defaultOptions: {
      queries: {
        // Polling stops while the tab is hidden (H21).
        refetchIntervalInBackground: false,
        refetchOnWindowFocus: true,
        staleTime: 1000,
        retry: (count, err) => !(err instanceof ApiError && err.status < 500) && count < 2,
      },
    },
  });
  return client;
}
