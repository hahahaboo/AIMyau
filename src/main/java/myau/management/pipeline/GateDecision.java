package myau.management.pipeline;

/**
 * Gate 對單一封包的決策結果。
 * Manager / Module 透過 Stage controller 或 holding 旗標影響決策；
 * 封包本身只存在 Pipeline 的 Stage 佇列中。
 */
public enum GateDecision {
    /** 立刻傳到下一個 Stage（或最終 process / send） */
    PASS,
    /** 留在本 Stage 佇列（FIFO） */
    HOLD,
    /** 跳過後續 Stage，立刻 process / send（對應 BackTrack mode 3 這類需求） */
    FORCE_PROCESS
}
