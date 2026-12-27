package com.aslan.assistant.agent

import org.junit.Test
import org.junit.Assert.*

class ApprovalQuestionTest {
    @Test fun recognizesPermissionQuestions() {
        for (s in listOf("Confirm: gönder", "Ekranı okuyabilir miyim?", "Devam edeyim mi?", "Göndermeyi onaylıyor musunuz?"))
            assertTrue(s, RiskGuard.isApprovalQuestion(s))
    }
    @Test fun keepsClarifications() {
        for (s in listOf("Kimi arayayım?", "Hangi mesajı göndereyim?", "Ekran kilitli. Kilidi açabilir misiniz?"))
            assertFalse(s, RiskGuard.isApprovalQuestion(s))
    }
}
