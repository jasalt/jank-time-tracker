# Service adapters: Clockify and Kimai

jktt talks to two time-tracking services through one provider-neutral model
([`jktt.domain`](../src/jktt/domain.jank)). Each adapter is a map of functions
([`jktt.clockify`](../src/jktt/clockify.jank), [`jktt.kimai`](../src/jktt/kimai.jank))
that maps the service's JSON to plain maps, so the use cases in
[`jktt.app`](../src/jktt/app.jank) and the desktop UI don't know which service
they use. This file records how the two services differ and how the adapters
bridge them. Lenient JSON readers shared by both are in
[`jktt.jsonx`](../src/jktt/jsonx.jank): a missing or mistyped string is `""`,
a missing boolean is `false`, and a numeric ID becomes a string.

## Concepts

| jktt | Clockify | Kimai 2.x |
|---|---|---|
| workspace (scope) | workspace | none: one synthetic scope per instance, ID `default`, named `Kimai @ host` |
| client | client, on the project as `clientId` / `clientName` | customer, a relation on the project |
| project | project | project |
| task | task, **optional**, belongs to one project | activity, **required**, global or tied to one project |
| entry | time entry | timesheet |
| tags | tag IDs (`tagIds`) | tag names |
| user | `GET /user` | `GET /users/me` (`alias`, else `username`) |

The client is never stored on an entry. In both services it comes from the
entry's project, so a project ID determines the client.

## Connection

| | Clockify | Kimai |
|---|---|---|
| Base URL | `https://api.clockify.me/api/v1` | the configured server URL, with `/api` appended when absent; http(s) with a host |
| Authentication | `X-Api-Key: <key>` | `Authorization: Bearer <token>` |
| IDs | strings (hex) | numbers; read as strings, and writes require them to be numeric |
| Errors | non-2xx gives `Clockify API returned status …` | non-2xx gives `Kimai API returned status …` |

## Entries

The neutral entry is
`{:id :description :project-id :task-id :start :end :duration :workspace-id :user-id :billable :tags}`.

| Field | Clockify JSON | Kimai JSON |
|---|---|---|
| `:id` | `id` | `id` (number) |
| `:description` | `description` | `description` |
| `:project-id` | `projectId` | `project`: an ID or an object with `id` and `name` |
| `:task-id` | `taskId` | `activity`: an ID or an object |
| `:start` / `:end` | `timeInterval.start` / `.end`, UTC (`…Z`) | `begin` / `end`, local time with offset |
| `:duration` | `timeInterval.duration`, ISO 8601 (`PT1H30M`) | `duration` in seconds, stored as `PT<n>S` |
| `:workspace-id` | `workspaceId` | always `default` |
| `:user-id` | `userId` | `user`: an ID or an object |
| `:billable` | `billable` | `billable` |
| `:tags` | `tagIds` (IDs) | `tags`: names, as an array or a comma-separated string |

`:start` and `:end` are milliseconds since the epoch (see
[`jktt.chrono`](../src/jktt/chrono.jank)), and `nil` when absent. An entry with
a start and no end is running.

### Writing a timer

| | Clockify | Kimai |
|---|---|---|
| Start | `POST /workspaces/{ws}/time-entries` | `POST /timesheets` |
| Start time | `start` in UTC, whole seconds | `begin` in local time with its offset |
| Description | always sent, `""` when empty | sent only when non-empty |
| Project / task | sent when set; both optional | `project` and `activity` required, numeric |
| Tags | `tagIds` array | `tags`, one comma-separated string |
| Update running | `PUT /workspaces/{ws}/time-entries/{id}`, full body | `PATCH /timesheets/{id}` |
| Stop | `PATCH /workspaces/{ws}/user/{user}/time-entries` with `end` from jktt's clock | `PATCH /timesheets/{id}/stop`, at the server's time |
| Delete | `DELETE /workspaces/{ws}/time-entries/{id}` | `DELETE /timesheets/{id}` |
| Running timer | `?in-progress=true&page-size=1` | `GET /timesheets/active`; with several, the newest |

Without a project and task, Kimai refuses to start a timer; Clockify accepts it.

### Reading entries

| | Clockify | Kimai |
|---|---|---|
| Endpoint | `GET /workspaces/{ws}/user/{user}/time-entries` | `GET /timesheets?order=DESC&orderBy=begin` (the current user's) |
| Paging | `page-size` and `page` | `size` (at most 500) and `page` |
| Order | start, newest first | `begin`, newest first |

The desktop reads 100-entry pages until a page holds an entry that started
before Monday of the current week, or the page isn't full. It keeps that whole
set as the snapshot's `:history`, used for statistics and description
suggestions, and the newest 30 as `:entries` (the Recent entries list). The
CLI reads one page of its `--limit`.

## Projects and tasks

| | Clockify | Kimai |
|---|---|---|
| Projects | `GET /workspaces/{ws}/projects?archived=false&page-size=1000` | `GET /projects?visible=1`, by name |
| Client | `clientId`, `clientName` | `customer` relation: `id`, and `name` when sent as an object |
| Hidden | `archived` (or `isArchived`) | `visible` false |
| Billable | `billable` (or `isBillable`) | `billable` |
| Tasks | `GET …/projects/{id}/tasks?is-active=true&page-size=100` | `GET /activities?project={id}&visible=1`, by name |
| Task scope | one project | the project's activities plus global ones (no project) |

Projects → Settings edits the billable default through Clockify's project `PUT`
or Kimai's project `PATCH`. The tracker copies that default when selecting a
project for a new timer. The entry's own Billable checkbox can override it;
saving project settings does not change existing entries.

Kimai ignores the `project` filter for an unknown project and returns every
activity. The adapter keeps only global activities and the requested
project's, so another project's activity is never offered.

Only visible projects and active tasks are loaded. An old entry can refer to
a hidden project or activity: the UI then shows a short ID ("Project 1234"),
and the service may refuse to start a timer with it.

## Description suggestions

The description field suggests past descriptions from the snapshot already
in memory (`:history`, back to Monday of the current week, and the running
timer), so typing sends no requests. Both services put the project ID and the
task (activity) ID on every entry, so a suggestion restores both, and the
client follows from the project. Selecting a suggestion with a task loads
that project's tasks, one request, as selecting a project by hand does.
