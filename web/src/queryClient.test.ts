import { describe, expect, it } from "vitest";
import { ApiError } from "./api/client";
import { makeQueryClient } from "./queryClient";

describe("global 401 handling", () => {
  it("a 401 from a query signs the user out and drops cached data", async () => {
    const c = makeQueryClient();
    c.setQueryData(["me"], { username: "operator1" });
    c.setQueryData(["tasks", 1], [1]);
    await c.fetchQuery({ queryKey: ["x"], queryFn: () => Promise.reject(new ApiError(401, {})), retry: false }).catch(() => undefined);
    expect(c.getQueryData(["me"])).toBeNull();
    expect(c.getQueryData(["tasks", 1])).toBeUndefined();
  });

  it("a 401 from a mutation does the same", async () => {
    const c = makeQueryClient();
    c.setQueryData(["me"], { username: "operator1" });
    await c
      .getMutationCache()
      .build(c, { mutationFn: () => Promise.reject(new ApiError(401, {})) })
      .execute(undefined)
      .catch(() => undefined);
    expect(c.getQueryData(["me"])).toBeNull();
  });

  it("other errors keep the session", async () => {
    const c = makeQueryClient();
    c.setQueryData(["me"], { username: "operator1" });
    await c.fetchQuery({ queryKey: ["y"], queryFn: () => Promise.reject(new ApiError(403, {})), retry: false }).catch(() => undefined);
    expect(c.getQueryData(["me"])).toEqual({ username: "operator1" });
  });
});
