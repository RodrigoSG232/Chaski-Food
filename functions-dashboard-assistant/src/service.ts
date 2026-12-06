import {createHash} from "node:crypto";
import {DashboardSource} from "./dashboardSource";
import {AnalysisError, AnalysisReply, AnalysisRequest} from "./policy";

export type AnalysisProvider = (request: AnalysisRequest, metrics: Record<string, unknown>) => Promise<string>;
type Entry = {hash: string; scopeKey: string; until: number; reply: Promise<AnalysisReply>};

/** Bounded warm-instance retry cache only: no shared collections or permanent chat history. */
export class DashboardAnalyst {
  private readonly requests = new Map<string, Entry>();
  constructor(private readonly source: DashboardSource, private readonly provider: AnalysisProvider,
    private readonly now: () => number = Date.now) {}

  async answer(uid: string, bearer: string, request: AnalysisRequest): Promise<AnalysisReply> {
    // Always recheck real permissions through foodApi, including before returning a cached answer.
    const snapshot = await this.source(request, bearer);
    const now = this.now();
    for (const [key, value] of this.requests) if (value.until <= now) this.requests.delete(key);
    const key = hash(`${uid}:${request.requestId}`), fingerprint = hash(JSON.stringify(request));
    const previous = this.requests.get(key);
    if (previous) {
      if (previous.hash !== fingerprint) throw new AnalysisError("already-exists", "La consulta ya fue utilizada con otros datos.");
      if (previous.scopeKey !== snapshot.scopeKey) throw new AnalysisError("failed-precondition", "La autorización cambió.", "SCOPE_CHANGED");
      return previous.reply;
    }
    if (this.requests.size >= 256) this.requests.delete(this.requests.keys().next().value!);
    const reply = Promise.resolve().then(async (): Promise<AnalysisReply> => ({
      contractVersion: 1, answer: await this.provider(request, snapshot.metrics), businessId: request.businessId,
      days: request.days, storeId: request.storeId, generatedAtEpochMillis: this.now(),
    }));
    const entry = {hash: fingerprint, scopeKey: snapshot.scopeKey, until: now + 10 * 60_000, reply};
    this.requests.set(key, entry);
    try { return await reply; }
    catch (error) { if (this.requests.get(key) === entry) this.requests.delete(key); throw error; }
  }
}
function hash(value: string) { return createHash("sha256").update(value).digest("hex"); }
