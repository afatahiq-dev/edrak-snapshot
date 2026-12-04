package com.isc.edrak.session.unrecorded;

import com.isc.edrak.mcp.McpToolService;
import com.isc.edrak.pain.PainMcpTools;
import com.isc.edrak.session.unrecorded.UnrecordedWords.Kind;
import com.isc.edrak.solution.SolutionMcpTools;
import com.isc.edrak.transaction.TransactionMcpTools;

/** The MCP tool an agent proposes each kind of unrecorded words with. */
final class UnrecordedWordsTools {

    private UnrecordedWordsTools() {
    }

    static String toolFor(Kind kind) {
        return switch (kind) {
            case PAIN -> PainMcpTools.TOOL_PROPOSE_PAIN;
            case TRANSACTION_PATTERN -> TransactionMcpTools.TOOL_PROPOSE_TRANSACTION_PATTERN;
            case SOLUTION -> SolutionMcpTools.TOOL_PROPOSE_SOLUTION;
            case KNOWLEDGE -> McpToolService.TOOL_PROPOSE_KNOWLEDGE;
        };
    }
}
