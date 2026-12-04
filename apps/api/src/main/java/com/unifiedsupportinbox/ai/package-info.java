/**
 * Optional AI assistance (summary, reply suggestion, urgency flag, Case topic) and on-click translation
 * (DEC-AI-GEMINI-001, DEC-TRANSLATION-001). Provider calls run on the server, never inside a database transaction.
 */
@ApplicationModule(displayName = "AI and translation")
package com.unifiedsupportinbox.ai;

import org.springframework.modulith.ApplicationModule;
