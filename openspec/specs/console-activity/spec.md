# console-activity Specification

## Purpose
TBD - created by archiving change add-activity-log. Update Purpose after archive.

## Requirements

### Requirement: The account's activity is recorded

The console SHALL record when a device signs in, when one signs out, when a sign-in is ended from
the profile, when every sign-in is ended, when a replayed sign-in token is caught, when the
hour's sign-in codes run out, when the agent changes an instrument override or sets or stops a
reminder, and when the production agent starts or stops. An event SHALL name the device and what happened, and SHALL NOT hold
the address or a code. A failed write SHALL be logged and SHALL NOT stop the action it describes.

#### Scenario: A sign-in is recorded by device

- **WHEN** the owner signs in on a phone and later signs out everywhere
- **THEN** the history holds a sign-in naming the device and a sign-out everywhere, and neither
  holds the address

#### Scenario: A history write that fails does not block a sign-in

- **WHEN** the activity write fails during a sign-in
- **THEN** the sign-in succeeds, and the failure is logged

### Requirement: One page shows the whole history

The console SHALL serve an Activity page that lists settings changes and account events together,
newest first and grouped by day, a page at a time, with filters for settings, sign-ins, security,
the agent and the system. It SHALL only
read. The settings page SHALL show its latest changes and link to the Activity page for the rest.

#### Scenario: Settings changes page through Activity

- **WHEN** more changes exist than one page holds
- **THEN** the Activity page shows the newest first with a link to older ones, and the settings
  page shows only the latest with a link to Activity
