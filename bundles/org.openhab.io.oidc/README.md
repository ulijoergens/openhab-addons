# OpenID Connect Login

This add-on lets users sign in to openHAB through an identity provider that speaks OpenID Connect, such as Keycloak.
The login page gets an additional button that leads to the provider.
The roles or groups of the user at the provider decide whether the user is an administrator in openHAB, a regular user, or may not sign in at all.

Signing in with an openHAB user name and password keeps working.
Keep at least one local administrator, so that you can still sign in when the provider is down.

## Prerequisites

- An openHAB with at least one administrator. The button does not appear before the first administrator has been created.
- An identity provider that openHAB and the browser both reach under the same `https` address.
- A provider that supports the authorization code flow with PKCE (`S256`) and client authentication with a signed JWT (`private_key_jwt`).

openHAB has to trust the certificate of the provider.
If it comes from your own certificate authority, import the certificate of that authority into the trust store of the Java installation that runs openHAB, then restart openHAB:

```shell
sudo keytool -importcert -cacerts -storepass changeit -alias home-ca -file home-ca.crt
```

## Setting Up Keycloak

These steps assume that Keycloak has a realm `home`, that openHAB is at `https://openhab.example.org`, and that the groups `openhab-admins` and `openhab-users` exist.

1. Create a client of the type OpenID Connect with the client ID `openhab`.
1. Turn on "Client authentication" and leave only "Standard flow" turned on.
1. Enter `https://openhab.example.org/auth/oidc/callback` as the only valid redirect URI.
1. Under "Advanced", set the PKCE code challenge method to `S256`.
1. Under "Credentials", choose "Signed Jwt" as the client authenticator and `RS256` as the signature algorithm.
1. Under "Keys", turn on "Use JWKS URL" and enter `https://openhab.example.org/auth/oidc/jwks`.
   If Keycloak cannot reach openHAB, import the output of the console command `openhab:oidc key` as a JSON Web Key Set instead.
1. Under "Client scopes", open `openhab-dedicated` and add a mapper of the type "Group Membership" with the token claim name `groups`.
   Turn "Full group path" off and "Add to ID token" on.

openHAB reads the ID token only.
Keycloak puts its realm roles into the access token by default, so a role mapper has to be added to the ID token as well if you want to use roles instead of groups.

## Configuration

The settings are under Settings → Add-on Settings → OpenID Connect Login, or in the file `services/oidc.cfg` in the configuration folder.

| Name            | Description                                                                          | Default              | Required |
|-----------------|--------------------------------------------------------------------------------------|----------------------|----------|
| `issuer`        | Issuer URL, exactly as the provider states it, always `https`                        |                      | yes      |
| `clientId`      | Client ID of openHAB at the provider                                                 |                      | yes      |
| `redirectUri`   | Address of openHAB as the browser reaches it, followed by `/auth/oidc/callback`      |                      | yes      |
| `providerName`  | Name on the login button                                                             | `Identity provider`  | no       |
| `roleClaim`     | Claim of the ID token with the roles or groups, with dots for a nested value         | `groups`             | no       |
| `adminValues`   | Values of the role claim that make the user an administrator, separated by commas    |                      | (1)      |
| `userValues`    | Values of the role claim that make the user a regular user, separated by commas      |                      | (1)      |
| `usernameClaim` | Claim of the ID token with the name for a new openHAB user                           | `preferred_username` | no       |
| `scopes`        | Scopes to request in addition to `openid`, separated by commas                       |                      | no       |
| `createUsers`   | Create an openHAB user at the first login; if `false`, only linked users can sign in | `true`               | no       |

(1) At least one of the two is needed.

```ini
issuer=https://kc.example.org/realms/home
clientId=openhab
redirectUri=https://openhab.example.org/auth/oidc/callback
providerName=Keycloak
adminValues=openhab-admins
userValues=openhab-users
```

The button appears as soon as the settings are usable.
Otherwise the openHAB log names the problem.

## Users

At the first login, the add-on creates an openHAB user and links it to the account at the provider.
The link uses the issuer and the subject of the account, so it survives a new user name at the provider.
The role is updated at every login.

A new account never takes over an existing openHAB user of the same name.
If the two belong together, link them on the [console](https://www.openhab.org/docs/administration/console.html):

| Command                              | Description                                                       |
|--------------------------------------|-------------------------------------------------------------------|
| `openhab:oidc list`                  | Lists the linked users with issuer and subject                    |
| `openhab:oidc link <user> <subject>` | Links an existing user to an account; the subject is its ID there |
| `openhab:oidc unlink <user>`         | Removes the link, but not the user                                |
| `openhab:oidc key`                   | Shows the public key that the provider needs                      |

## Limits

- openHAB asks the provider only at login. When an account is disabled or loses its role there, open openHAB sessions continue with the old role.
  End them with `openhab:users clearSessions <user>`.
- Signing out of openHAB does not sign the user out at the provider.
- Users who were created through the provider have no usable openHAB password. They cannot create API tokens on the token page, because it asks for one. An administrator can create tokens with `openhab:users addApiToken <user> <name> <scope>`.
- The private key of openHAB is in `secrets/oidc_client_key.json` in the userdata folder. If the file is deleted, openHAB creates a new key at the next start.
