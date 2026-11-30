# NIDUVIA 1.0.0 API contract

All API paths below are relative to `https://family.cloudata.solutions/niduvia/api`.
JSON fields use snake_case. IDs are strings. Dates are ISO 8601 UTC. Family isolation is mandatory.
Parent web authentication uses an HttpOnly session cookie and same-origin requests. Agent authentication uses `Authorization: Bearer <device_token>`; device tokens can only act for their enrolled device and child.

## Parent endpoints

- `POST /auth/register`: `{name,email,password,family_name}`. Creates a family and parent when registration enabled. No default credentials. Returns user/family, sets session cookie.
- `POST /auth/login`: `{email,password}`. Same response.
- `POST /auth/logout`, `GET /auth/me`.
- `GET /dashboard`: `{family,children,devices,alerts,requests,usage}`.
- `GET /children`, `POST /children`: `{name,age,avatar_color}`.
- `GET /children/{id}/policy`, `PUT /children/{id}/policy`: policy object below.
- `POST /children/{id}/pairing-code`: `{platform:"windows"|"android"}` => `{code,expires_at}`; one-use, ten-minute expiry.
- `GET /devices`, `POST /devices/{id}/revoke`.
- `GET /requests`, `POST /requests/{id}/approve`: `{minutes:15}`; `POST /requests/{id}/deny`.
- `GET /reports?days=7`: `{daily_usage,top_apps,blocked_events}`.
- `GET /alerts`, `POST /alerts/{id}/read`.
- `GET /geofences`, `POST /geofences`: `{child_id,name,latitude,longitude,radius_meters}`; `DELETE /geofences/{id}`.
- `GET /downloads`: available real artifacts and checksums only; never advertise a missing installer as downloadable.

## Device endpoints

- `POST /devices/enroll`: `{code,platform,name,agent_version,user_sid?}` => `{device_token,device_id,child:{id,name},policy}`. Public endpoint protected by pairing-code entropy, expiry, one-use and rate limiting.
- `GET /agent/policy`: `{policy,child,server_time,usage_today_seconds,bonus_minutes,remaining_seconds}`.
- `POST /agent/heartbeat`: `{battery_level?,permissions:{...},agent_version,status?}`.
- `POST /agent/events`: `{events:[{event_id,type,occurred_at,app_name?,domain?,duration_seconds?,latitude?,longitude?,payload?}]}`. Idempotent event IDs. Types: `usage`, `blocked_app`, `blocked_web`, `location`, `sos`, `permission_change`. Cap batch size and event durations; no content, keystrokes or covert recording.
- `POST /agent/requests`: `{type:"extra_time",minutes,reason}`.

## Policy shape

`{id?,version,child_id?,timezone:"America/Lima",daily_limit_minutes:120,bedtime_start:"21:00",bedtime_end:"07:00",blocked_apps:[],app_limits:{},blocked_domains:[],allowed_domains:[],blocked_categories:[],safe_search:true,paused:false,location_enabled:false}`.

Policy versions are server-assigned. A paused policy blocks protected activity. Daily and app limits count active foreground use, with date boundaries in policy timezone. app_limits maps executable/package name to minutes. Lists contain executable/package names or normalized hostnames. Cached policy must remain effective offline; usage events queue for later sync. Parent must see last contact and missing permissions; successful policy save is not proof of application on an offline device. Agents report applied policy version.

## Platform scope

Windows: visible configuration UI, Windows service, enrolled child SID only, foreground usage, process restrictions, screen-time/session lock, hosts-based domain filtering and SafeSearch, offline persistence. Do not affect parent accounts. Explicitly disclose that a child with administrator access can remove controls.

Android: visible enrollment and permissions wizard, foreground protection service, Usage Access, Accessibility enforcement for app restrictions, opt-in location, battery, SOS, DNS VPN filtering where implemented. Never claim the VPN active until consent/service succeeds. No message/call scraping, camera/microphone capture or hidden install.

Web: Spanish, responsive, Cloudata palette, useful empty states, verified downloads, no fake protection statuses. Settings disabled/annotated when unsupported. Clear distinction between requested policy, reported applied version and offline device.
