# 1. Record architecture decisions

Date: 2026-12-04

## Status

Accepted

## Context

This fork adds a sync protocol, a home server and device-specific behavior on top of upstream QRAlarm. Several of those choices are expensive to undo once two devices and a server depend on them, and the reasons behind them are easy to lose between sessions and between agents working on the code.

## Decision

We will use Architecture Decision Records, as described by Michael Nygard in "Documenting Architecture Decisions", kept in `doc/adr/` and committed with the code that enacts them.

## Consequences

Decisions that are costly to reverse get a short written record of their context and trade-offs. Each record costs a few minutes to write, and records are append-only: a changed decision gets a new record that supersedes the old one instead of an edit.
