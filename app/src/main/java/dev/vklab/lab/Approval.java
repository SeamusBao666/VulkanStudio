package dev.vklab.lab;

/** Chosen locally. Never exposed as a Studio operation or included in an invitation. */
enum Approval {
    MANUAL("手动审批"), AUTO("自动审批");
    final String title;
    Approval(String title){this.title=title;}
}
