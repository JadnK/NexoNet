package de.jadenk.nexonet.node.service;

public enum ServiceState {
    PREPARING,
    STARTING,
    RUNNING,
    STOPPING,
    STOPPED,
    CRASHED;

    public boolean alive() {
        return this != STOPPED && this != CRASHED;
    }
}
