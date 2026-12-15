import http from "k6/http";
import exec from "k6/execution";
import { check, fail, sleep } from "k6";

const base = __ENV.BASE_URL || "http://localhost:8080";
const phase = __ENV.PHASE || "measured";
const steps = __ENV.A_STEPS ? JSON.parse(__ENV.A_STEPS) : {
  levels: [50], ramp_seconds: 5, settle_seconds: 30, measure_seconds: 75, tail_seconds: 15,
};
const holdSeconds = steps.settle_seconds + steps.measure_seconds + steps.tail_seconds;
const stepSeconds = steps.ramp_seconds + holdSeconds;
const roundsPerSession = 15;
const customers = ["an.customer@byteme.example", "binh.customer@byteme.example", "chi.customer@byteme.example"];

let token;
let roundsRemaining = 0;

function loadOptions() {
  if (phase === "smoke") return { vus: 1, iterations: 1 };
  if (phase === "measured") {
    return { stages: steps.levels.flatMap((target) => [
      { duration: steps.ramp_seconds + "s", target },
      { duration: holdSeconds + "s", target },
    ]) };
  }
  return { scenarios: { workload: {
    executor: "constant-vus",
    vus: Number(__ENV.VUS || "20"),
    duration: __ENV.DURATION || "60s",
  } } };
}

export const options = {
  ...loadOptions(),
  setupTimeout: "120s",
  summaryTrendStats: ["avg", "med", "p(90)", "p(95)", "p(99)", "max"],
};

function tagged(name, accessToken) {
  const tags = { name };
  const headers = { "Content-Type": "application/json" };
  if (accessToken) headers.Authorization = "Bearer " + accessToken;
  if (phase === "measured" && name !== "setup_login") {
    const elapsed = (Date.now() - exec.scenario.startTime) / 1000;
    const index = Math.floor(elapsed / stepSeconds);
    const position = elapsed - index * stepSeconds;
    const start = steps.ramp_seconds + steps.settle_seconds;
    if (index >= 0 && index < steps.levels.length && position >= start && position < start + steps.measure_seconds) {
      tags.capacity_vus = String(steps.levels[index]);
      tags.active_vus = String(exec.instance.vusActive);
    }
  }
  return { headers, tags };
}

function successful(response, name) {
  return check(response, { [name + " HTTP 200"]: (result) => result.status === 200 });
}

function login(email, name) {
  const response = http.post(base + "/api/auth/token",
    JSON.stringify({ email, password: __ENV.DEMO_PASSWORD }), tagged(name));
  if (!successful(response, name)) return undefined;
  const accessToken = response.json("accessToken");
  if (typeof accessToken !== "string" || !accessToken) exec.test.abort("Successful login returned no JWT");
  return accessToken;
}

export function setup() {
  if (!__ENV.DEMO_PASSWORD) fail("Set DEMO_PASSWORD to the password in the demo seed");
  if (!login(customers[0], "setup_login")) fail("Fixture login failed");
}

export default function () {
  if (roundsRemaining === 0) {
    const email = customers[(exec.vu.idInTest - 1) % customers.length];
    token = login(email, "login");
    if (!token) {
      sleep(0.1);
      return;
    }
    roundsRemaining = roundsPerSession;
  }

  successful(http.get(base + "/api/foods", tagged("foods")), "foods");
  successful(http.get(base + "/api/foods/search?q=ph%E1%BB%9F", tagged("food_search")), "food_search");
  successful(http.get(base + "/api/cart", tagged("cart", token)), "cart");
  roundsRemaining -= 1;
  sleep(0.1);
}

export function handleSummary(data) {
  return { [__ENV.SUMMARY_PATH || "stdout"]: JSON.stringify(data, null, 2) };
}
