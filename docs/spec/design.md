# Access Control design

We shoukd add Asspect Oriented Programming to the java code to implement access controls, i.e. filter what is returned based on identity and role

We will need a users table with entries for administrators and a groups and roles table
The user table should have an entry for each citizen with a password stored as a one way hash of their actual password, which should be set to 'password-<citizen id>'
For normal citizens they will only be allowed read access to their own citizen, birth, marriage, address record and those of their children under 18.
Dead citizens should be removed from users table.
Citizens should not be added to the user table if under 18.

The users table should have citizen id, password, context columns
The context column will contain json data, for normal citizens it will be empty

```json
{ "scopes":
    [ 
        "voters": {      
            {"national": <role_id>},
            {"constituencies": [ 
                {"id": <con_id>, "role": <role_id> },
                {"id": <con_id>, "role": <role_id> }
            }
        },
        "registars": {      
            {"national": <role_id>},
            {"constituencies": [ 
                {"id": <con_id>, "role": <role_id> },
                {"id": <con_id>, "role": <role_id> }
            }
        },
        "locations": {      
            {"national": <role_id>},
            {"constituencies": [ 
                {"id": <con_id>, "role": <role_id> },
                {"id": <con_id>, "role": <role_id> }
            }
        },
        "users": {      
            {"national": <role_id>},
            {"constituencies": [ 
                {"id": <con_id>, "role": <role_id> },
                {"id": <con_id>, "role": <role_id> }
            }
        }
    ]
}
```

Scopes are...
voters - managers of voter data including their addresses
registars - manager of births deaths and marriages
locations - manager of addresses, post codes, places
citizens - manage citizenship, create new citizens for immigrants and manage status etc
users - manage users

So for a voters group user they can operate on voters in any constituency in their list
for registars they can operate on births, deaths, marriages and divorces that relate to people domicle in the
constituency.
for location they operate on postcodes, addresses and places in the constituencies
citizen role only has a national scope.

So the "national" role is optional as is the "constituencies" list
The national role applies to any contituency not in their constituency list.
entries in the the consituency list overrides their national role for that contituency

## roles

The roles table contains

role_id, role_name

Role names...

READ
UPDATE
CREATE
DELETE
ADMIN
GRANT
REVOKE

Grant and Revoke only apply to users, they allow the user to grant or revoke access.

Admin means all CRUD access

The implementation should be flexible enough to allow additional json entries to be added so there will need to be a scopes table that defines what each scope can do, is that possible?sorrys