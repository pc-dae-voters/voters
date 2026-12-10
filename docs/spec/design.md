# Voters Enhancements

I want to add support for parlimentry elections.

## Loader Updates

please have the loader add the 2024 results to the new Election table (see below), inventing candidates for loosing parties by finding a voter in that constituency and making them the candidate for a party that received votes in the constitunecy, See /Users/paul/go/src/github.com/pc-dae-voters/data/2024-results-by-constituency.csv. Add a citizen and voter record of each winning candidate with them registered as a voter in the constituency they reperesent.

Lets update the data loader to ensure there are at least 100 (1000 if citizen count is 1 million or more) voters per consituency, again inventing post codes etc.

## API changes

The API should return the current sitting MP name and their party code for constituency when returning constituency information. Clicking on the MP name takes you to their voter record, everyone who can view the constituency information is able to view an elected MP's voter record as well as those of other candidates.

The sitting MP name and party are obtained by the API using the most recent election with a DECLARED status, see below

Add a parliament that returns the number of seats won by each party and a screen in the front end to display the house chamber with coloured dots for members of each party etc

New database tables...

## Party

code - short code, 'INVALID' for invalid otherwise party abbreviations like CON, LAB, LD
name - 'Invalid' for invalid votes, otherwise party name

All independent candidates, not associated with a party will be code IND name Independant

## Elections

election id
Election date in YYYY-MM-DD format
Status, SCHEDULED, OPEN, CLOSED, DECLARED
Constituency id
winner (candidate citizen id)

## Candidates

election id
Constituency id
party code
candidate (citizen id)
votes

This should give us the data needed to support election and parliament elements in the voters-api, no restrictions who can on access to election results.
votes will be empty until the election date.

When an Admin adds a new Election it has SCHEDULED status. The admin sets the date and the type, national means the Election Manager creates an entry for all constituencies, by-election means the admin provides the constituency and a single entry is created. The API will need to provide a constituency or national admin with an API to add candidates to an election.

OPEN is set by a background Election manager process on the date of the election and the status is updated to OPEN and voters can submit votes. When the application date (see below) changed to the next day or beyond the election manager sets the status to CLOSED and the opportunity to submit votes ends. It then processes all the votes and updates the status to DECLARED and sets the winner to the candidate with the most votes.

on the election date voters will be able to login and register a vote for a candidate in their constituency, with an option to spoil their vote, i.e. invalid.

To accommdate this we need a votes table....

## Votes

election id
constituency id
voter_id
candidate citizen id.

## Simulator

We also need a simualation manager that has a separate API that can be used to set the virtual date. So rather than the data loaders and applications (data loaders, Voters API and Election Manager) using real system time, they should get date from the simulator table which will contain the date, initially set to the current date. Then the simulator API can be used to manually advance the date (never move it backwards) or change the speed it advances at.
Default is to advance one day every hour, but this could be speeded up to a maximum of a day every minute or slowed down to real time.

The simulator should also do population management, adding life events, i.e. registering voters when they become 18, adding births, deaths, marriages, deaths, people moving house (possibly to new constituencies), new imigrants randomly, initially using a similar algorithim as the loader uses to generate realistic data but lets make this configurable via the simulator API.

A national admin will have access to the simulator API.