package de.jadenk.nexonet.node.auth;

import java.util.Set;

/**
 * What permission checks need to know about tasks: the category of a task and which tasks use a template.
 * Lets grants such as {@code services.console@#Freunde} and per-user access limits work without the auth
 * package depending on the task package.
 */
public interface ScopeIndex {

    ScopeIndex EMPTY = new ScopeIndex() {
        @Override
        public String categoryOf(String task) {
            return "";
        }

        @Override
        public Set<String> tasksUsingTemplate(String template) {
            return Set.of();
        }
    };

    /** Category of the task, empty for the main network or an unknown task. */
    String categoryOf(String task);

    /** Tasks whose own templates include this one. The global templates belong to no task. */
    Set<String> tasksUsingTemplate(String template);
}
