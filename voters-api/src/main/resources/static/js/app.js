// Voter register web UI, a single page app using the voters API, served by the API at /.
// Routes, in the URL's hash:
//   #/                        dashboard
//   #/<resource>?<filters>    list, e.g. #/voters?constituencyId=12&page=2
//   #/<resource>/new?<values> create form, the values prefill it, e.g. #/voters/new?citizenId=5
//   #/<resource>/<id>         record, with its related records, edit and delete
//   #/account                 the signed in user, their access and password
// The API needs a token, from signing in, kept in localStorage. Only the sections and actions the user has access to
// are shown, from /api/auth/me's permissions, the API checks them too.
'use strict';

const API = 'api';

// Column, field and filter helpers
const col = (name, label, opts = {}) => ({ name, label, ...opts });
const link = (resource, idField) => ({ resource, idField });
const field = (name, label, opts = {}) => ({ name, label, type: 'text', ...opts });

// Each resource's list columns, list filters, form fields and related records. A column's sort is the API's sort
// property, columns without one can't be sorted. A related list's params are its filters and add, if set, prefills
// its create form.
const RESOURCES = {
  voters: {
    title: 'Voters', singular: 'Voter', group: 'Register',
    label: r => r.citizenName || `Voter ${r.id}`,
    columns: [
      col('id', 'ID', { sort: 'id', num: true }),
      col('citizenName', 'Name', { sort: 'citizen.surname.name', link: link('citizens', 'citizenId') }),
      col('address', 'Address', { sort: 'address.address', link: link('addresses', 'addressId') }),
      col('postcode', 'Postcode', { sort: 'address.postcode' }),
      col('constituencyName', 'Constituency', { sort: 'address.constituencyName', link: link('constituencies', 'constituencyId') }),
      col('openRegister', 'Open register', { sort: 'openRegister', bool: true }),
      col('registrationDate', 'Registered', { sort: 'registrationDate' }),
    ],
    filters: [
      field('id', 'Voter ID', { type: 'number' }), field('q', 'Name'), field('citizenId', 'Citizen', { type: 'ref', ref: 'citizens' }), field('postcode', 'Postcode'), field('place', 'Place'),
      field('constituency', 'Constituency'), field('openRegister', 'Open register', { type: 'bool' }),
    ],
    fields: [
      field('citizenId', 'Citizen', { type: 'ref', ref: 'citizens', required: true }),
      field('addressId', 'Address', { type: 'ref', ref: 'addresses', required: true }),
      field('openRegister', 'On the open register', { type: 'checkbox' }),
      field('registrationDate', 'Registration date', { type: 'date', hint: 'Defaults to today' }),
    ],
  },
  citizens: {
    title: 'Citizens', singular: 'Citizen', group: 'Register',
    label: r => [r.firstName, r.surname].filter(Boolean).join(' ') || `Citizen ${r.id}`,
    columns: [
      col('id', 'ID', { sort: 'id', num: true }),
      col('firstName', 'First name', { sort: 'firstName.name' }),
      col('surname', 'Surname', { sort: 'surname.name' }),
      col('gender', 'Gender', { sort: 'gender' }),
      col('statusDescription', 'Status'),
      col('birthDate', 'Born', { sort: 'birthDate' }),
      col('died', 'Died', { sort: 'died' }),
      col('voterId', 'Voter', { link: link('voters', 'voterId') }),
    ],
    filters: [
      field('id', 'Citizen ID', { type: 'number' }), field('q', 'Name'),
      field('gender', 'Gender', { type: 'select', options: ['M', 'F'] }),
      field('statusCode', 'Status', { type: 'select', optionsFrom: 'citizen-statuses', optionValue: 'code', optionLabel: 'description' }),
      field('alive', 'Alive', { type: 'bool' }),
    ],
    fields: [
      field('firstName', 'First name', { required: true, hint: 'Added to the names if new' }),
      field('surname', 'Surname', { required: true, hint: 'Added to the names if new' }),
      field('gender', 'Gender', { type: 'select', options: ['M', 'F'], required: true }),
      field('statusCode', 'Status', { type: 'select', optionsFrom: 'citizen-statuses', optionValue: 'code', optionLabel: 'description' }),
      field('died', 'Date of death', { type: 'date' }),
    ],
    related: r => [
      { title: 'Voter registration', resource: 'voters', params: { citizenId: r.id }, add: r.voterId ? null : { citizenId: r.id } },
      { title: 'Birth record', resource: 'births', params: { citizenId: r.id }, add: { citizenId: r.id, firstName: r.firstName, surname: r.surname, gender: r.gender } },
      { title: 'Children', resource: 'births', params: { parentId: r.id }, add: { [r.gender === 'F' ? 'motherId' : 'fatherId']: r.id, surname: r.surname } },
      { title: 'Marriages', resource: 'marriages', params: { citizenId: r.id }, add: { partner1Id: r.id } },
      { title: 'Record changes', resource: 'citizen-changes', params: { citizenId: r.id }, add: { citizenId: r.id } },
    ],
  },
  constituencies: {
    title: 'Constituencies', singular: 'Constituency', group: 'Geography',
    label: r => r.name,
    columns: [
      col('name', 'Name', { sort: 'name', link: link('constituencies', 'id') }),
      col('code', 'Code', { sort: 'code' }),
      col('nation', 'Nation', { sort: 'nation' }),
      col('region', 'Region', { sort: 'region' }),
      col('ctype', 'Type', { sort: 'ctype' }),
      col('area', 'Area', { sort: 'area', num: true }),
      col('member', 'Member', { render: memberCell }),
    ],
    filters: [
      field('q', 'Name or code'),
      field('nation', 'Nation', { type: 'select', optionsUrl: 'constituencies/nations' }),
      field('region', 'Region', { type: 'select', optionsUrl: 'constituencies/regions' }),
      field('partyCode', 'Member\'s party', { type: 'select', optionsFrom: 'parties', optionValue: 'code', optionLabel: 'name' }),
      field('vacant', 'Vacant', { type: 'select', options: ['true'], labels: { true: 'Vacant only' } }),
    ],
    fields: [
      field('name', 'Name', { required: true }), field('code', 'Code'), field('tla', 'Three letter abbreviation'),
      field('nation', 'Nation'), field('region', 'Region'), field('ctype', 'Type'), field('area', 'Area', { type: 'number' }),
    ],
    related: r => [
      { title: 'Contests', resource: 'contests', params: { constituencyId: r.id } },
      { title: 'Vacancies', resource: 'vacancies', params: { constituencyId: r.id } },
      { title: 'Voters', resource: 'voters', params: { constituencyId: r.id } },
      { title: 'Addresses', resource: 'addresses', params: { constituencyId: r.id }, add: { constituencyId: r.id } },
      { title: 'Postcodes', resource: 'postcodes', params: { conCode: r.code }, add: { conCode: r.code } },
    ],
  },
  addresses: {
    title: 'Addresses', singular: 'Address', group: 'Geography',
    label: r => r.address,
    columns: [
      col('id', 'ID', { sort: 'id', num: true }),
      col('address', 'Address', { sort: 'address', link: link('addresses', 'id') }),
      col('postcode', 'Postcode', { sort: 'postcode', link: link('postcodes', 'postcode') }),
      col('placeName', 'Place', { sort: 'place.name', link: link('places', 'placeId') }),
      col('constituencyName', 'Constituency', { sort: 'constituencyName', link: link('constituencies', 'constituencyId') }),
    ],
    filters: [field('id', 'Address ID', { type: 'number' }), field('q', 'Address'), field('postcode', 'Postcode'), field('place', 'Place'), field('constituency', 'Constituency')],
    fields: [
      field('address', 'Address', { required: true, wide: true }),
      field('postcode', 'Postcode', { required: true }),
      field('placeId', 'Place', { type: 'ref', ref: 'places' }),
      field('countryId', 'Country', { type: 'ref', ref: 'countries' }),
      field('constituencyId', 'Constituency', { type: 'ref', ref: 'constituencies', hint: 'Leave empty to use the postcode\'s constituency' }),
    ],
    related: r => [
      { title: 'Voters at this address', resource: 'voters', params: { addressId: r.id }, add: { addressId: r.id } },
    ],
  },
  postcodes: {
    title: 'Postcodes', singular: 'Postcode', group: 'Geography', idField: 'postcode',
    label: r => r.postcode,
    columns: [
      col('postcode', 'Postcode', { sort: 'postcode', link: link('postcodes', 'postcode') }),
      col('conCode', 'Constituency code', { sort: 'conCode' }),
      col('constituencyName', 'Constituency', { sort: 'constituencyName', link: link('constituencies', 'constituencyId') }),
    ],
    filters: [field('q', 'Postcode starts with'), field('constituency', 'Constituency'), field('conCode', 'Constituency code')],
    fields: [
      field('postcode', 'Postcode', { required: true, readonlyOnEdit: true }),
      field('conCode', 'Constituency code', { required: true }),
    ],
    related: r => [
      { title: 'Addresses', resource: 'addresses', params: { postcode: r.postcode }, add: { postcode: r.postcode } },
      { title: 'Voters', resource: 'voters', params: { postcode: r.postcode } },
    ],
  },
  places: {
    title: 'Places', singular: 'Place', group: 'Geography',
    label: r => r.name,
    columns: [
      col('id', 'ID', { sort: 'id', num: true }),
      col('name', 'Name', { sort: 'name', link: link('places', 'id') }),
      col('countryName', 'Country', { link: link('countries', 'countryId') }),
    ],
    filters: [field('q', 'Name'), field('country', 'Country')],
    fields: [field('name', 'Name', { required: true }), field('countryId', 'Country', { type: 'ref', ref: 'countries' })],
    related: r => [
      { title: 'Addresses', resource: 'addresses', params: { placeId: r.id }, add: { placeId: r.id } },
      { title: 'Voters', resource: 'voters', params: { placeId: r.id } },
      { title: 'Births', resource: 'births', params: { placeId: r.id } },
    ],
  },
  countries: {
    title: 'Countries', singular: 'Country', group: 'Geography',
    label: r => r.name,
    columns: [col('id', 'ID', { sort: 'id', num: true }), col('name', 'Name', { sort: 'name', link: link('countries', 'id') })],
    filters: [field('q', 'Name')],
    fields: [field('name', 'Name', { required: true })],
    related: r => [{ title: 'Places', resource: 'places', params: { countryId: r.id }, add: { countryId: r.id } }],
  },
  births: {
    title: 'Births', singular: 'Birth', group: 'Life events',
    label: r => `Birth of ${[r.firstName, r.surname].filter(Boolean).join(' ') || r.citizenName || r.id}`,
    columns: [
      col('id', 'ID', { sort: 'id', num: true, link: link('births', 'id') }),
      col('citizenName', 'Citizen', { link: link('citizens', 'citizenId') }),
      col('firstName', 'Name at birth'),
      col('date', 'Date', { sort: 'date' }),
      col('placeName', 'Place', { link: link('places', 'placeId') }),
      col('fatherName', 'Father', { link: link('citizens', 'fatherId') }),
      col('motherName', 'Mother', { link: link('citizens', 'motherId') }),
    ],
    filters: [field('id', 'Birth ID', { type: 'number' }), field('q', 'Name'), field('citizenId', 'Citizen', { type: 'ref', ref: 'citizens' }), field('parent', 'Parent\'s name'), field('place', 'Place')],
    fields: [
      field('citizenId', 'Citizen', { type: 'ref', ref: 'citizens' }),
      field('date', 'Date of birth', { type: 'date', required: true }),
      field('firstName', 'First name at birth'), field('surname', 'Surname at birth'),
      field('gender', 'Gender', { type: 'select', options: ['M', 'F'] }),
      field('placeId', 'Place', { type: 'ref', ref: 'places' }),
      field('fatherId', 'Father', { type: 'ref', ref: 'citizens' }),
      field('motherId', 'Mother', { type: 'ref', ref: 'citizens' }),
    ],
  },
  marriages: {
    title: 'Marriages', singular: 'Marriage', group: 'Life events',
    label: r => `${r.partner1Name} and ${r.partner2Name}`,
    columns: [
      col('id', 'ID', { sort: 'id', num: true, link: link('marriages', 'id') }),
      col('partner1Name', 'Partner', { link: link('citizens', 'partner1Id') }),
      col('partner2Name', 'Partner', { link: link('citizens', 'partner2Id') }),
      col('marriedDate', 'Married', { sort: 'marriedDate' }),
      col('divorcedDate', 'Divorced', { sort: 'divorcedDate' }),
    ],
    filters: [field('id', 'Marriage ID', { type: 'number' }), field('q', 'Partner\'s name'), field('citizenId', 'Partner', { type: 'ref', ref: 'citizens' }), field('current', 'Still married', { type: 'bool' })],
    fields: [
      field('partner1Id', 'Partner', { type: 'ref', ref: 'citizens', required: true }),
      field('partner2Id', 'Partner', { type: 'ref', ref: 'citizens', required: true }),
      field('marriedDate', 'Marriage date', { type: 'date', required: true }),
      field('divorcedDate', 'Divorce date', { type: 'date' }),
    ],
  },
  'citizen-changes': {
    title: 'Record changes', singular: 'Record change', group: 'Life events',
    label: r => `Change ${r.id} to ${r.citizenName}`,
    columns: [
      col('id', 'ID', { sort: 'id', num: true, link: link('citizen-changes', 'id') }),
      col('citizenName', 'Citizen', { link: link('citizens', 'citizenId') }),
      col('changeDate', 'Date', { sort: 'changeDate' }),
      col('details', 'Details', { json: true }),
    ],
    filters: [field('id', 'Change ID', { type: 'number' }), field('q', 'Citizen\'s name'), field('citizenId', 'Citizen', { type: 'ref', ref: 'citizens' })],
    fields: [
      field('citizenId', 'Citizen', { type: 'ref', ref: 'citizens', required: true }),
      field('changeDate', 'Date', { type: 'date', required: true }),
      field('details', 'Details', { type: 'json', wide: true, hint: 'A JSON object, e.g. {"type": "surname_change"}' }),
    ],
  },
  elections: {
    title: 'Elections', singular: 'Election', group: 'Elections',
    label: r => r.name,
    columns: [
      col('name', 'Name', { sort: 'name', link: link('elections', 'id') }),
      col('electionDate', 'Polling day', { sort: 'electionDate', date: true }),
      col('type', 'Type', { sort: 'type', render: r => r.type === 'NATIONAL' ? 'General election' : 'By-election' }),
      col('status', 'Status', { sort: 'status', render: r => statusPill(r.status) }),
      col('constituency', 'Constituency', { sort: 'constituencyName', link: link('constituencies', 'constituencyId') }),
      col('contests', 'Contests', { num: true }),
    ],
    filters: [
      field('q', 'Name'),
      field('type', 'Type', { type: 'select', options: ['NATIONAL', 'BY_ELECTION'], labels: { NATIONAL: 'General election', BY_ELECTION: 'By-election' } }),
      field('status', 'Status', { type: 'select', options: ['SCHEDULED', 'OPEN', 'CLOSED', 'DECLARED'] }),
      field('from', 'From', { type: 'date' }), field('to', 'To', { type: 'date' }),
    ],
    fields: [
      field('name', 'Name', { required: true, hint: 'e.g. General election 2029' }),
      field('electionDate', 'Polling day', { type: 'date', required: true, hint: 'After today' }),
      field('type', 'Type', { type: 'select', options: ['NATIONAL', 'BY_ELECTION'], labels: { NATIONAL: 'General election', BY_ELECTION: 'By-election' }, required: true, readonlyOnEdit: true }),
      field('constituencyId', 'Constituency', { type: 'ref', ref: 'constituencies', readonlyOnEdit: true, hint: 'By-elections only' }),
      field('pollsOpen', 'Polls open', { type: 'time', hint: 'Defaults to 07:00' }),
      field('pollsClose', 'Polls close', { type: 'time', hint: 'Defaults to 22:00' }),
    ],
    detailFields: ['openedAt', 'closedAt', 'declaredAt', 'createdBy'],
    related: r => [
      { title: r.type === 'NATIONAL' ? 'Contests' : 'Contest', resource: 'contests', params: { electionId: r.id } },
    ],
  },
  contests: {
    title: 'Contests', singular: 'Contest', group: 'Elections',
    label: r => `${r.constituency}, ${r.election}`,
    columns: [
      col('constituency', 'Constituency', { sort: 'constituency.name', link: link('contests', 'id') }),
      col('election', 'Election', { sort: 'election.electionDate', link: link('elections', 'electionId') }),
      col('electionDate', 'Polling day', { date: true }),
      col('status', 'Status', { render: r => statusPill(r.status) }),
      col('winner', 'Winner', { render: r => winnerCell(r) }),
      col('turnout', 'Turnout', { render: r => r.turnout === null || r.turnout === undefined ? '<span class="muted">–</span>' : pct(r.turnout) }),
      col('majority', 'Majority', { num: true }),
    ],
    filters: [
      field('constituency', 'Constituency'),
      field('electionId', 'Election', { type: 'select', optionsFrom: 'elections', optionValue: 'id', optionLabel: 'name' }),
      field('status', 'Status', { type: 'select', options: ['SCHEDULED', 'OPEN', 'CLOSED', 'DECLARED'] }),
    ],
    fields: [],
    detailFields: ['electorate', 'votesCast'],
    extra: r => contestResults(r),
    related: r => [
      { title: 'Candidates', resource: 'candidates', params: { contestId: r.id }, add: r.status === 'SCHEDULED' ? { contestId: r.id } : null },
    ],
  },
  candidates: {
    title: 'Candidates', singular: 'Candidate', group: 'Elections',
    label: r => `${r.name}, ${r.partyName}`,
    columns: [
      col('name', 'Candidate', { link: link('candidates', 'id') }),
      col('partyName', 'Party', { render: r => `${swatch(r.partyColour || 'var(--muted)')}${esc(r.partyName)}` }),
      col('constituency', 'Constituency', { link: link('contests', 'contestId') }),
      col('election', 'Election', { link: link('elections', 'electionId') }),
      col('votes', 'Votes', { num: true }),
      col('share', 'Share', { render: r => r.share === null || r.share === undefined ? '<span class="muted">–</span>' : pct(r.share) }),
      col('elected', 'Elected', { render: r => r.elected ? '<span class="pill yes">Elected</span>' : '' }),
    ],
    filters: [
      field('electionId', 'Election', { type: 'select', optionsFrom: 'elections', optionValue: 'id', optionLabel: 'name' }),
      field('contestId', 'Contest', { type: 'ref', ref: 'contests' }),
      field('partyCode', 'Party', { type: 'select', optionsFrom: 'parties', optionValue: 'code', optionLabel: 'name' }),
      field('citizenId', 'Citizen', { type: 'ref', ref: 'citizens' }),
    ],
    fields: [
      field('contestId', 'Contest', { type: 'ref', ref: 'contests', required: true }),
      field('partyCode', 'Party', { type: 'select', optionsFrom: 'parties', optionValue: 'code', optionLabel: 'name', required: true }),
      field('citizenId', 'Citizen', { type: 'ref', ref: 'citizens', searchParams: { alive: true }, required: true, hint: 'A voter, 18 or over' }),
    ],
    detailFields: ['voterId', 'nominatedBy'],
  },
  parties: {
    title: 'Parties', singular: 'Party', group: 'Elections', idField: 'code',
    label: r => r.name,
    columns: [
      col('name', 'Name', { sort: 'name', link: link('parties', 'code'), render: r => `${swatch(r.colour)}<a href="${href('parties', r.code)}">${esc(r.name)}</a>` }),
      col('code', 'Code', { sort: 'code' }),
      col('colour', 'Colour', { render: r => `<code>${esc(r.colour)}</code>` }),
      col('abstains', 'Doesn\'t take seats', { bool: true }),
    ],
    filters: [field('q', 'Name or code')],
    fields: [
      field('code', 'Code', { required: true, readonlyOnEdit: true, hint: 'Up to 10 letters, e.g. LAB' }),
      field('name', 'Name', { required: true }),
      field('colour', 'Colour', { required: true, hint: 'e.g. #E4003B' }),
      field('abstains', 'Its members don\'t take their seats', { type: 'checkbox' }),
    ],
    related: r => [
      { title: 'Members', resource: 'constituencies', params: { partyCode: r.code } },
      { title: 'Candidates', resource: 'candidates', params: { partyCode: r.code } },
    ],
  },
  vacancies: {
    title: 'Vacancies', singular: 'Vacancy', group: 'Elections',
    label: r => `${r.constituency} vacancy, ${fmtDate(r.vacatedOn)}`,
    columns: [
      col('constituency', 'Constituency', { link: link('vacancies', 'id') }),
      col('member', 'Former member', { link: link('citizens', 'memberCitizenId') }),
      col('partyCode', 'Party', { link: link('parties', 'partyCode') }),
      col('vacatedOn', 'Vacated', { sort: 'vacatedOn', date: true }),
      col('reason', 'Reason', { sort: 'reason' }),
      col('byElectionDate', 'By-election', { date: true, link: link('elections', 'byElectionId') }),
      col('filledOn', 'Filled', { date: true }),
    ],
    filters: [
      field('open', 'Not yet filled', { type: 'select', options: ['true'], labels: { true: 'Open only' } }),
      field('reason', 'Reason', { type: 'select', options: ['DEATH', 'RESIGNATION'] }),
      field('constituencyId', 'Constituency', { type: 'ref', ref: 'constituencies' }),
    ],
    fields: [],
  },
  'first-names': {
    title: 'First names', singular: 'First name', group: 'Reference data',
    label: r => r.name,
    columns: [col('id', 'ID', { sort: 'id', num: true }), col('name', 'Name', { sort: 'name', link: link('first-names', 'id') }), col('gender', 'Gender', { sort: 'gender' })],
    filters: [field('q', 'Name'), field('gender', 'Gender', { type: 'select', options: ['M', 'F'] })],
    fields: [field('name', 'Name', { required: true }), field('gender', 'Gender', { type: 'select', options: ['M', 'F'] })],
    related: r => [{ title: 'Citizens', resource: 'citizens', params: { firstName: r.name } }],
  },
  surnames: {
    title: 'Surnames', singular: 'Surname', group: 'Reference data',
    label: r => r.name,
    columns: [col('id', 'ID', { sort: 'id', num: true }), col('name', 'Name', { sort: 'name', link: link('surnames', 'id') })],
    filters: [field('q', 'Name')],
    fields: [field('name', 'Name', { required: true })],
    related: r => [{ title: 'Citizens', resource: 'citizens', params: { surname: r.name } }],
  },
  users: {
    title: 'Users', singular: 'User', group: 'Administration',
    label: r => r.citizenName ? `${r.citizenName} (${r.username})` : r.username,
    columns: [
      col('id', 'ID', { sort: 'id', num: true }),
      col('username', 'Username', { sort: 'username', link: link('users', 'id') }),
      col('citizenName', 'Citizen', { link: link('citizens', 'citizenId') }),
      col('context', 'Roles', { json: true }),
    ],
    filters: [field('id', 'User ID', { type: 'number' }), field('q', 'Username'), field('name', 'Citizen\'s name'), field('citizenId', 'Citizen', { type: 'ref', ref: 'citizens' })],
    fields: [
      field('username', 'Username', { hint: 'Defaults to the citizen\'s ID' }),
      field('citizenId', 'Citizen', { type: 'ref', ref: 'citizens' }),
      field('password', 'Password', { type: 'password', hint: 'At least 8 characters, leave empty to keep the password' }),
      field('context', 'Roles', { type: 'json', wide: true, hint: 'e.g. {"scopes": {"voters": {"national": "READ", "constituencies": [{"id": 218, "role": "ADMIN"}]}}}' }),
    ],
  },
  'citizen-statuses': {
    title: 'Citizen statuses', singular: 'Citizen status', group: 'Reference data',
    label: r => r.description || r.code,
    columns: [col('id', 'ID', { sort: 'id', num: true }), col('code', 'Code', { sort: 'code', link: link('citizen-statuses', 'id') }), col('description', 'Description', { sort: 'description' })],
    filters: [],
    fields: [field('code', 'Code', { required: true }), field('description', 'Description')],
    related: r => [{ title: 'Citizens', resource: 'citizens', params: { statusCode: r.code } }],
  },
};

// How a reference field finds a resource's records, see refsearch.js: param is the list filter the typed text is given
// to, default q, summary tells matches with the same name apart, details are shown for the highlighted match
const join = (...parts) => parts.filter(p => p !== null && p !== undefined && p !== '').join(', ');
const PICK = {
  citizens: {
    summary: r => join(r.gender, r.birthDate && `born ${fmtDate(r.birthDate)}`, r.died && `died ${fmtDate(r.died)}`, r.statusDescription),
    details: async r => {
      const voter = r.voterId ? await api(`voters/${r.voterId}`).catch(() => null) : null;
      return [['Citizen ID', r.id], ['Gender', r.gender], ['Born', fmtDate(r.birthDate)], ['Died', fmtDate(r.died)],
        ['Status', r.statusDescription], ['Voter ID', r.voterId], ['Address', voter && join(voter.address, voter.postcode)],
        ['Constituency', voter?.constituencyName]];
    },
  },
  contests: {
    param: 'constituency',
    summary: r => join(r.election, r.status),
    details: async r => [['Election', r.election], ['Polling day', fmtDate(r.electionDate)], ['Status', r.status], ['Electorate', r.electorate]],
  },
  constituencies: {
    summary: r => join(r.code, r.region || r.nation),
    details: async r => [['Code', r.code], ['Nation', r.nation], ['Region', r.region], ['Type', r.ctype]],
  },
  addresses: {
    summary: r => join(r.postcode, r.constituencyName),
    details: async r => [['Postcode', r.postcode], ['Place', r.placeName], ['Constituency', r.constituencyName]],
  },
  places: { summary: r => r.countryName },
};

const PAGING = ['page', 'size', 'sort'];
const DETAIL_LABELS = {
  openedAt: 'Polls opened', closedAt: 'Polls closed', declaredAt: 'Declared', createdBy: 'Created by',
  electorate: 'Electorate', votesCast: 'Votes cast', voterId: 'Voter ID', nominatedBy: 'Nominated by',
};
const main = document.getElementById('main');
const TOKEN_KEY = 'voters-token';

// The signed in user, from /api/auth/me
let me = null;

const storage = {
  get: () => { try { return localStorage.getItem(TOKEN_KEY); } catch { return null; } },
  set: token => { try { localStorage.setItem(TOKEN_KEY, token); } catch { /* the token only lasts until reload */ } },
  clear: () => { try { localStorage.removeItem(TOKEN_KEY); } catch { /* nothing stored */ } },
};
let token = storage.get();

// Whether the user can perform the operation on some of the resource's records
const can = (resource, op = 'READ') => Boolean(me?.permissions?.[resource]?.includes(op));

// --- Utilities

const esc = v => String(v ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const fmtNum = n => Number(n).toLocaleString('en-GB');
const idOf = (def, r) => r[def.idField || 'id'];
const href = (resource, id, params) => `#/${resource}${id !== undefined ? '/' + encodeURIComponent(id) : ''}${qs(params)}`;

function qs(params) {
  const entries = Object.entries(params || {}).filter(([, v]) => v !== undefined && v !== null && v !== '');
  return entries.length ? '?' + new URLSearchParams(entries).toString() : '';
}

class SignedOut extends Error {}

// A new request id, sent as X-Request-ID with each call, see the README's Request, correlation and trace IDs. The
// server returns it, or one it made if this wasn't sent, in the response's X-Request-ID
function newRequestId() {
  if (globalThis.crypto?.randomUUID) return globalThis.crypto.randomUUID();
  const b = globalThis.crypto.getRandomValues(new Uint8Array(16));
  b[6] = (b[6] & 0x0f) | 0x40;
  b[8] = (b[8] & 0x3f) | 0x80;
  const h = [...b].map(x => x.toString(16).padStart(2, '0')).join('');
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

// An error response's message, with its request id when the server failed, so a user can quote it and its log lines
// and trace can be found
function problemMessage(res, body, sent) {
  const message = body?.detail || body?.message || `${res.status} ${res.statusText}`;
  const id = body?.requestId || res.headers?.get?.('X-Request-ID') || sent;
  return res.status >= 500 && id ? `${message} (request id ${id})` : message;
}

async function api(path, options = {}) {
  const requestId = newRequestId();
  const res = await fetch(`${API}/${path}`, {
    ...options,
    headers: {
      Accept: 'application/json',
      'X-Request-ID': requestId,
      ...(options.body ? { 'Content-Type': 'application/json' } : {}),
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
  });
  if (res.status === 204) return null;
  const body = await res.json().catch(() => null);
  if (res.status === 401 && path !== 'auth/login') {
    signedOut(body?.detail);
    throw new SignedOut(body?.detail || 'Sign in again');
  }
  if (!res.ok) throw new Error(problemMessage(res, body, requestId));
  return body;
}

function signedOut(message) {
  token = null;
  me = null;
  storage.clear();
  Object.keys(optionCache).forEach(k => delete optionCache[k]);
  loginView(message);
}

const optionCache = {};
async function options(f) {
  const key = f.optionsUrl || f.optionsFrom;
  if (!optionCache[key]) {
    optionCache[key] = f.optionsUrl
      ? api(f.optionsUrl).then(list => list.map(v => [v, v]))
      : api(`${f.optionsFrom}?size=500`).then(p => p.content.map(r => [r[f.optionValue], r[f.optionLabel] || r[f.optionValue]]));
    optionCache[key].catch(() => delete optionCache[key]);
  }
  return f.options ? f.options.map(v => [v, f.labels?.[v] || v]) : optionCache[key];
}

function toast(message) {
  const el = document.getElementById('toast');
  el.textContent = message;
  el.hidden = false;
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => { el.hidden = true; }, 3500);
}

function cell(c, r) {
  if (c.render) return c.render(r);
  const v = r[c.name];
  if (c.bool) return v ? '<span class="pill yes">Yes</span>' : '<span class="pill no">No</span>';
  if (c.json) return v ? `<code>${esc(JSON.stringify(v))}</code>` : '';
  if (v === null || v === undefined || v === '') return '<span class="muted">–</span>';
  const text = c.num && typeof v === 'number' ? fmtNum(v) : c.date ? esc(fmtDate(v))
    : typeof v === 'string' && /^\d\d:\d\d:\d\d$/.test(v) ? esc(v.slice(0, 5))
    : typeof v === 'string' && /^\d{4}-\d\d-\d\dT\d\d:\d\d/.test(v) ? `${esc(fmtDate(v))} ${esc(v.slice(11, 16))}` : esc(v);
  const target = c.link && r[c.link.idField];
  return target !== undefined && target !== null ? `<a href="${href(c.link.resource, target)}">${text}</a>` : text;
}

// --- Navigation

// The virtual date and rate, see GET /api/clock, refreshed every minute while signed in
const fmtRate = rate => rate >= 1440 ? 'a day a minute' : rate >= 24 ? `${fmtNum(Math.round(rate / 24))} day${rate >= 48 ? 's' : ''} an hour`
  : rate > 1 ? `${fmtNum(rate)}× real time` : 'real time';
async function renderClock() {
  clearTimeout(renderClock.timer);
  const el = document.getElementById('clock');
  if (!me) { el.innerHTML = ''; return; }
  try {
    const c = await api('clock');
    const day = new Date(c.simNow).toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' });
    const time = c.simNow.slice(11, 16);
    el.innerHTML = `<span class="clock-date">${esc(day)} ${esc(time)}</span><span class="muted">${c.paused ? 'paused' : esc(fmtRate(c.effectiveRate))}</span>`;
  } catch { el.innerHTML = ''; }
  renderClock.timer = setTimeout(renderClock, 60000);
}

// The chat panel, js/chat.js, for the signed in user, if they may use the chat and it's available
let chat = null;
let chatFor = null;
function renderChat() {
  const key = me && token ? `${me.username} ${token}` : null;
  if (key === chatFor) return;
  chat?.destroy();
  chatFor = key;
  chat = key && window.mountChat ? window.mountChat({ token: () => token, user: me, onSignedOut: signedOut }) : null;
}

function renderUser() {
  renderChat();
  renderClock();
  const el = document.getElementById('user');
  el.innerHTML = me ? `<a href="#/account" title="Your account">${esc(me.name)}</a><button type="button" id="sign-out">Sign out</button>` : '';
  document.getElementById('sign-out')?.addEventListener('click', () => {
    signedOut();
    toast('Signed out');
  });
}

function renderNav(active) {
  const groups = {};
  for (const [key, def] of Object.entries(RESOURCES)) if (can(key)) (groups[def.group] ||= []).push([key, def]);
  document.getElementById('nav').innerHTML =
    `<a href="#/" class="${active ? '' : 'active'}">Dashboard</a>` +
    (can('parliament') ? `<a href="#/parliament" class="${active === 'parliament' ? 'active' : ''}">Parliament</a>` : '') +
    (me?.citizenId ? `<a href="#/ballot" class="${active === 'ballot' ? 'active' : ''}">Your ballot</a>` : '') +
    Object.entries(groups).map(([group, items]) => `<h2>${esc(group)}</h2>` +
      items.map(([key, def]) => `<a href="#/${key}" class="${key === active ? 'active' : ''}">${esc(def.title)}</a>`).join('')).join('');
}

document.querySelector('.nav-toggle').addEventListener('click', e => {
  const nav = document.getElementById('nav');
  const open = nav.classList.toggle('open');
  e.currentTarget.setAttribute('aria-expanded', String(open));
});

// --- Views

async function dashboard() {
  renderNav(null);
  main.innerHTML = `<div class="page-head"><div><h1>Dashboard</h1><div class="muted">Synthetic UK voter register · the records you have access to</div></div></div>
    <div class="quick">
      ${can('citizens') ? '<form class="card filters" data-go="citizens" data-param="q"><label>Find a citizen<input name="v" placeholder="e.g. Jane Smith"></label><button class="primary">Search</button></form>' : ''}
      ${can('voters') ? '<form class="card filters" data-go="voters" data-param="postcode"><label>Voters by postcode<input name="v" placeholder="e.g. SW1A 1AA"></label><button class="primary">Search</button></form>' : ''}
      ${can('constituencies') ? '<form class="card filters" data-go="constituencies" data-param="q"><label>Find a constituency<input name="v" placeholder="e.g. Bristol"></label><button class="primary">Search</button></form>' : ''}
    </div>
    <div id="stats"><p class="muted">Loading statistics…</p></div>`;
  main.querySelectorAll('form[data-go]').forEach(form => form.addEventListener('submit', e => {
    e.preventDefault();
    location.hash = href(form.dataset.go, undefined, { [form.dataset.param]: form.v.value.trim() });
  }));
  try {
    const s = await api('statistics');
    const stat = (value, label, to) => `<a class="stat" href="${to}"><div class="value">${fmtNum(value)}</div><div class="label">${esc(label)}</div></a>`;
    const breakdown = [
      can('voters') && stat(s.votersOnOpenRegister, 'Voters on the open register', '#/voters?openRegister=true'),
      can('citizens') && stat(s.citizensAlive, 'Citizens alive', '#/citizens?alive=true'),
      can('citizens') && stat(s.citizensMale, 'Male citizens', '#/citizens?gender=M'),
      can('citizens') && stat(s.citizensFemale, 'Female citizens', '#/citizens?gender=F'),
    ].filter(Boolean);
    document.getElementById('stats').innerHTML =
      `<div class="stats">${Object.entries(s.counts).map(([k, v]) => stat(v, RESOURCES[k]?.title || k, `#/${k}`)).join('')}</div>
       ${breakdown.length ? `<h2>Breakdown</h2><div class="stats">${breakdown.join('')}</div>` : ''}`;
  } catch (e) {
    if (e instanceof SignedOut) return;
    document.getElementById('stats').innerHTML = `<div class="error">${esc(e.message)}</div>`;
  }
}

// A paged, sortable table of a resource's records. Used by the list view and the related lists on a record's page,
// navigate is called with the new params when the page or sort changes.
async function renderTable(container, resource, params, navigate) {
  const def = RESOURCES[resource];
  container.innerHTML = '<p class="muted">Loading…</p>';
  let page;
  try {
    page = await api(resource + qs(params));
  } catch (e) {
    if (e instanceof SignedOut) return;
    container.innerHTML = `<div class="error">${esc(e.message)}</div>`;
    return;
  }
  const [sortField, sortDir] = (params.sort || '').split(',');
  const info = page.page;
  if (!page.content.length) {
    container.innerHTML = '<div class="empty">No records found.</div>';
    return;
  }
  container.innerHTML = `<div class="table-wrap"><table><thead><tr>${def.columns.map(c => {
      if (!c.sort) return `<th scope="col">${esc(c.label)}</th>`;
      const active = sortField === c.sort;
      const arrow = active ? (sortDir === 'desc' ? ' ↓' : ' ↑') : '';
      return `<th scope="col" aria-sort="${active ? (sortDir === 'desc' ? 'descending' : 'ascending') : 'none'}"><button type="button" data-sort="${esc(c.sort)}">${esc(c.label)}${arrow}</button></th>`;
    }).join('')}<th></th></tr></thead>
    <tbody>${page.content.map(r => `<tr>${def.columns.map((c, i) =>
      `<td class="${c.num ? 'num' : ''}">${cell(c, r)}</td>`).join('')}<td><a href="${href(resource, idOf(def, r))}" aria-label="Open ${esc(def.label(r))}">Open</a></td></tr>`).join('')}</tbody></table></div>
    <div class="pager"><span>${fmtNum(info.totalElements)} record${info.totalElements === 1 ? '' : 's'} · page ${info.number + 1} of ${fmtNum(Math.max(info.totalPages, 1))}</span>
      <span class="actions"><button type="button" data-page="${info.number - 1}" ${info.number <= 0 ? 'disabled' : ''}>Previous</button>
      <button type="button" data-page="${info.number + 1}" ${info.number + 1 >= info.totalPages ? 'disabled' : ''}>Next</button></span></div>`;
  container.querySelectorAll('[data-sort]').forEach(b => b.addEventListener('click', () => {
    const dir = sortField === b.dataset.sort && sortDir !== 'desc' ? 'desc' : 'asc';
    navigate({ ...params, sort: `${b.dataset.sort},${dir}`, page: undefined });
  }));
  container.querySelectorAll('[data-page]').forEach(b => b.addEventListener('click', () => {
    navigate({ ...params, page: Number(b.dataset.page) || undefined });
  }));
}

async function filterInput(f, value) {
  const name = `name="${esc(f.name)}"`;
  if (f.type === 'bool') {
    return `<select ${name}><option value="">Any</option>${[['true', 'Yes'], ['false', 'No']].map(([v, l]) =>
      `<option value="${v}" ${value === v ? 'selected' : ''}>${l}</option>`).join('')}</select>`;
  }
  if (f.type === 'select') {
    const opts = await options(f).catch(() => []);
    return `<select ${name}><option value="">Any</option>${opts.map(([v, l]) =>
      `<option value="${esc(v)}" ${String(value) === String(v) ? 'selected' : ''}>${esc(l)}</option>`).join('')}</select>`;
  }
  if (f.type === 'ref') return refInput(f, value, `filter-${f.name}`, false);
  return `<input ${name} type="${{ number: 'number', date: 'date' }[f.type] || 'search'}" value="${esc(value ?? '')}">`;
}

async function list(resource, params) {
  const def = RESOURCES[resource];
  renderNav(resource);
  const filterParams = Object.fromEntries(Object.entries(params).filter(([k]) => !PAGING.includes(k)));
  const known = new Set(def.filters.map(f => f.name));
  const extra = Object.entries(filterParams).filter(([k]) => !known.has(k));
  main.innerHTML = `<div class="page-head"><div><h1>${esc(def.title)}</h1>
      ${extra.length ? `<div class="muted">Filtered by ${extra.map(([k, v]) => `${esc(k)} = ${esc(v)}`).join(', ')} · <a href="#/${resource}">clear</a></div>` : ''}</div>
      ${can(resource, 'CREATE') ? `<a class="button primary" href="${href(resource, 'new', Object.fromEntries(extra))}">New ${esc(def.singular.toLowerCase())}</a>` : ''}</div>
    ${def.filters.length ? `<form class="card filters" id="filters">${(await Promise.all(def.filters.map(async f =>
      `<label>${esc(f.label)}${await filterInput(f, params[f.name])}</label>`))).join('')}
      <button class="primary">Filter</button><a class="button" href="#/${resource}">Reset</a></form>` : ''}
    <div class="card" id="results"></div>`;
  const form = document.getElementById('filters');
  if (form) {
    def.filters.filter(f => f.type === 'ref').forEach(f => watchRef(form, f, `filter-${f.name}`));
    form.addEventListener('submit', e => {
      e.preventDefault();
      const values = Object.fromEntries(extra);
      for (const f of def.filters) values[f.name] = form.elements[f.name].value.trim();
      location.hash = href(resource, undefined, { ...values, sort: params.sort });
    });
  }
  await renderTable(document.getElementById('results'), resource, params, p => { location.hash = href(resource, undefined, p); });
}

async function detail(resource, id) {
  const def = RESOURCES[resource];
  renderNav(resource);
  main.innerHTML = '<p class="muted">Loading…</p>';
  let r;
  try {
    r = await api(`${resource}/${encodeURIComponent(id)}`);
  } catch (e) {
    if (e instanceof SignedOut) return;
    main.innerHTML = `<div class="error">${esc(e.message)}</div><p><a href="#/${resource}">Back to ${esc(def.title.toLowerCase())}</a></p>`;
    return;
  }
  const shown = new Set();
  const rows = [];
  const allCols = [...def.columns, ...def.fields.map(f => col(f.name, f.label, f.type === 'json' ? { json: true } : {})),
    ...(def.detailFields || []).map(name => col(name, DETAIL_LABELS[name] || name, { num: true }))];
  for (const c of allCols) {
    if (shown.has(c.name) || shown.has(`label:${c.label}`) || c.name.endsWith('Id') && allCols.some(o => o.link?.idField === c.name)) continue;
    shown.add(c.name);
    shown.add(`label:${c.label}`);
    const value = c.json && r[c.name] ? `<pre class="json">${esc(JSON.stringify(r[c.name], null, 2))}</pre>` : cell(c, r);
    rows.push(`<dt>${esc(c.label)}</dt><dd>${value}</dd>`);
  }
  const related = (def.related ? def.related(r) : []).filter(rel => can(rel.resource));
  const editRoles = resource === 'users' && !can('users', 'UPDATE') && (can('users', 'GRANT') || can('users', 'REVOKE'));
  main.innerHTML = `<div class="page-head"><div><div class="crumbs"><a href="#/${resource}">${esc(def.title)}</a></div>
      <h1>${esc(def.label(r))}</h1></div>
      <div class="actions">${can(resource, 'UPDATE') ? '<button type="button" id="edit">Edit</button>' : ''}
        ${editRoles ? '<button type="button" id="edit-roles">Edit roles</button>' : ''}
        ${can(resource, 'DELETE') ? '<button type="button" class="danger" id="delete">Delete</button>' : ''}</div></div>
    <section class="card" id="record"><dl class="fields">${rows.join('')}</dl></section>
    ${def.extra ? '<div id="extra"></div>' : ''}
    ${related.map((rel, i) => `<section class="card"><div class="related-head"><h2>${esc(rel.title)}</h2>
      ${rel.add && can(rel.resource, 'CREATE') ? `<a class="button" href="${href(rel.resource, 'new', rel.add)}">Add</a>` : ''}</div><div id="related-${i}"></div></section>`).join('')}`;

  if (def.extra) document.getElementById('extra').innerHTML = await def.extra(r);
  document.getElementById('edit')?.addEventListener('click', () => editForm(resource, r));
  document.getElementById('edit-roles')?.addEventListener('click', () => rolesForm(r));
  const del = document.getElementById('delete');
  del?.addEventListener('click', async () => {
    if (!del.classList.contains('confirm')) {
      del.classList.add('confirm');
      del.textContent = 'Confirm delete';
      setTimeout(() => { del.classList.remove('confirm'); del.textContent = 'Delete'; }, 4000);
      return;
    }
    try {
      await api(`${resource}/${encodeURIComponent(idOf(def, r))}`, { method: 'DELETE' });
      toast(`${def.singular} deleted`);
      location.hash = `#/${resource}`;
    } catch (e) {
      toast(e.message);
    }
  });
  related.forEach((rel, i) => {
    const container = document.getElementById(`related-${i}`);
    const show = params => renderTable(container, rel.resource, params, show);
    show({ ...rel.params, size: 10 });
  });
}

async function formInput(f, value, editing) {
  const attrs = `name="${esc(f.name)}" id="f-${esc(f.name)}" ${f.required ? 'required' : ''} ${editing && f.readonlyOnEdit ? 'readonly' : ''}`;
  if (f.type === 'checkbox') return `<input type="checkbox" ${attrs} ${value ? 'checked' : ''}>`;
  if (f.type === 'select') {
    const opts = await options(f).catch(() => []);
    return `<select ${attrs}><option value=""></option>${opts.map(([v, l]) =>
      `<option value="${esc(v)}" ${String(value ?? '') === String(v) ? 'selected' : ''}>${esc(l)}</option>`).join('')}</select>`;
  }
  if (f.type === 'json') return `<textarea ${attrs} rows="5">${esc(value ? JSON.stringify(value, null, 2) : '')}</textarea>`;
  if (f.type === 'password') return `<input type="password" autocomplete="new-password" ${attrs}>`;
  if (f.type === 'ref') return refInput(f, value, `f-${f.name}`, editing && f.readonlyOnEdit);
  const type = { date: 'date', time: 'time', number: 'number' }[f.type] || 'text';
  return `<input type="${type}" ${type === 'number' ? 'step="any"' : ''} ${attrs} value="${esc(value ?? '')}">`;
}

// A reference field, found by typing its record's name, see refsearch.js. The hidden input has the field's name and the
// id, which is what the form submits
function refInput(f, value, id, readonly) {
  return `<span class="ref-search"><input type="hidden" name="${esc(f.name)}" value="${esc(value ?? '')}">
      <input type="search" id="${esc(id)}" ${f.required ? 'required' : ''} ${readonly ? 'readonly' : ''} placeholder="Start typing a name">
      <span class="ref-pop"><ul class="ref-matches" id="${esc(id)}-matches"></ul><span class="ref-details" id="${esc(id)}-details"></span></span>
    </span><span class="hint" id="${esc(id)}-out"></span>`;
}

function watchRef(form, f, id) {
  const def = RESOURCES[f.ref];
  const pick = PICK[f.ref] || {};
  return refSearch({
    input: document.getElementById(id),
    hidden: form.elements[f.name],
    list: document.getElementById(`${id}-matches`),
    details: document.getElementById(`${id}-details`),
    out: document.getElementById(`${id}-out`),
  }, {
    noun: def.singular.toLowerCase(),
    search: text => api(`${f.ref}${qs({ ...f.searchParams, [pick.param || 'q']: text, size: 10 })}`).then(p => p.content),
    get: refId => api(`${f.ref}/${encodeURIComponent(refId)}`),
    idOf: r => idOf(def, r),
    label: def.label,
    summary: pick.summary,
    details: pick.details,
    url: refId => href(f.ref, refId),
    open: url => window.open(url, '_blank', 'noopener'),
  });
}

function readForm(def, form) {
  const body = {};
  for (const f of def.fields) {
    const el = form.elements[f.name];
    if (f.type === 'checkbox') body[f.name] = el.checked;
    else if (f.type === 'json') body[f.name] = el.value.trim() ? JSON.parse(el.value) : null;
    else if (f.type === 'ref' || f.type === 'number') body[f.name] = el.value.trim() === '' ? null : Number(el.value);
    else body[f.name] = el.value.trim() === '' ? null : el.value.trim();
  }
  return body;
}

async function editForm(resource, record, prefill = {}) {
  const def = RESOURCES[resource];
  const editing = Boolean(record);
  const values = { ...(record || {}), ...prefill };
  renderNav(resource);
  const fields = await Promise.all(def.fields.map(async f => `<label class="${f.wide || f.type === 'json' ? 'wide' : ''}" for="f-${esc(f.name)}">
      ${esc(f.label)}${f.required ? ' *' : ''}${await formInput(f, values[f.name], editing)}
      ${f.hint ? `<span class="hint">${esc(f.hint)}</span>` : ''}</label>`));
  const title = editing ? `Edit ${def.label(record)}` : `New ${def.singular.toLowerCase()}`;
  main.innerHTML = `<div class="page-head"><div><div class="crumbs"><a href="#/${resource}">${esc(def.title)}</a></div><h1>${esc(title)}</h1></div></div>
    <form class="card" id="edit-form" novalidate><div class="form-grid">${fields.join('')}</div>
      <div id="form-error"></div>
      <div class="actions"><button class="primary">${editing ? 'Save' : 'Create'}</button>
      <a class="button" href="${editing ? href(resource, idOf(def, record)) : '#/' + resource}" id="cancel">Cancel</a></div></form>`;
  const form = document.getElementById('edit-form');
  def.fields.filter(f => f.type === 'ref').forEach(f => watchRef(form, f, `f-${f.name}`));
  if (editing) document.getElementById('cancel').addEventListener('click', e => { e.preventDefault(); route(); });
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const error = document.getElementById('form-error');
    error.innerHTML = '';
    if (!form.reportValidity()) return;
    let body;
    try {
      body = readForm(def, form);
    } catch {
      error.innerHTML = '<div class="error">Details must be valid JSON</div>';
      return;
    }
    try {
      const saved = editing
        ? await api(`${resource}/${encodeURIComponent(idOf(def, record))}`, { method: 'PUT', body: JSON.stringify({ ...record, ...body }) })
        : await api(resource, { method: 'POST', body: JSON.stringify(body) });
      toast(`${def.singular} ${editing ? 'saved' : 'created'}`);
      const target = href(resource, idOf(def, saved));
      if (location.hash === target) route(); else location.hash = target;
    } catch (err) {
      error.innerHTML = `<div class="error" style="margin-bottom:12px">${esc(err.message)}</div>`;
    }
  });
  form.elements[0]?.focus();
}

// Changes a user's roles, for users with the GRANT or REVOKE role but not UPDATE, see PUT /api/users/{id}/context
async function rolesForm(user) {
  renderNav('users');
  const [scopes, roles] = await Promise.all([api('access/scopes'), api('access/roles')]).catch(() => [[], []]);
  main.innerHTML = `<div class="page-head"><div><div class="crumbs"><a href="#/users">Users</a></div><h1>Roles of ${esc(RESOURCES.users.label(user))}</h1></div></div>
    <form class="card" id="roles-form"><div class="form-grid"><label class="wide" for="f-context">Roles
      <textarea id="f-context" name="context" rows="10">${esc(JSON.stringify(user.context || {}, null, 2))}</textarea>
      <span class="hint">Scopes: ${scopes.map(s => `${esc(s.name)}${s.constituencyScoped ? '' : ' (national only)'}`).join(', ')}. Roles: ${roles.map(r => esc(r.name)).join(', ')}.</span></label></div>
      <div id="form-error"></div>
      <div class="actions"><button class="primary">Save</button><a class="button" href="${href('users', user.id)}">Cancel</a></div></form>`;
  const form = document.getElementById('roles-form');
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const error = document.getElementById('form-error');
    let context;
    try {
      context = form.context.value.trim() ? JSON.parse(form.context.value) : {};
    } catch {
      error.innerHTML = '<div class="error">Roles must be valid JSON</div>';
      return;
    }
    try {
      await api(`users/${user.id}/context`, { method: 'PUT', body: JSON.stringify(context) });
      toast('Roles saved');
      location.hash = href('users', user.id);
    } catch (err) {
      error.innerHTML = `<div class="error" style="margin-bottom:12px">${esc(err.message)}</div>`;
    }
  });
}

async function account() {
  renderNav(null);
  const rows = Object.entries(me.permissions).map(([resource, ops]) =>
    `<tr><td>${RESOURCES[resource] ? `<a href="#/${resource}">${esc(RESOURCES[resource].title)}</a>` : esc(resource)}</td><td>${ops.map(esc).join(', ')}</td></tr>`).join('');
  main.innerHTML = `<div class="page-head"><div><h1>${esc(me.name)}</h1><div class="muted">Signed in as ${esc(me.username)}${me.citizenId ? ` · <a href="${href('citizens', me.citizenId)}">your citizen record</a>` : ''}</div></div></div>
    <section class="card"><h2>Your access</h2>
      <div class="table-wrap"><table><thead><tr><th scope="col">Records</th><th scope="col">You can</th></tr></thead><tbody>${rows}</tbody></table></div>
      ${Object.keys(me.context?.scopes || {}).length ? `<h2 style="margin-top:16px">Your roles</h2><pre class="json">${esc(JSON.stringify(me.context, null, 2))}</pre>` : ''}</section>
    <form class="card" id="password-form"><h2>Change your password</h2><div class="form-grid">
      <label for="current">Current password<input type="password" id="current" name="current" autocomplete="current-password" required></label>
      <label for="new">New password<input type="password" id="new" name="new" autocomplete="new-password" minlength="8" required><span class="hint">At least 8 characters</span></label>
      <label for="again">New password again<input type="password" id="again" name="again" autocomplete="new-password" required></label></div>
      <div id="password-error"></div>
      <div class="actions"><button class="primary">Change password</button></div></form>
    <section class="card"><h2>Sign out everywhere</h2><p class="muted">Signs you out on every device and of the command line client.</p>
      <button type="button" class="danger" id="logout-all">Sign out everywhere</button></section>`;
  const form = document.getElementById('password-form');
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const error = document.getElementById('password-error');
    error.innerHTML = '';
    if (!form.reportValidity()) return;
    if (form.new.value !== form.again.value) {
      error.innerHTML = '<div class="error" style="margin-bottom:12px">The new passwords don\'t match</div>';
      return;
    }
    try {
      const result = await api('auth/password', { method: 'POST', body: JSON.stringify({ currentPassword: form.current.value, newPassword: form.new.value }) });
      token = result.token;
      storage.set(token);
      form.reset();
      toast('Password changed, your other sessions are signed out');
    } catch (err) {
      error.innerHTML = `<div class="error" style="margin-bottom:12px">${esc(err.message)}</div>`;
    }
  });
  document.getElementById('logout-all').addEventListener('click', async () => {
    try {
      await api('auth/logout', { method: 'POST' });
    } catch { /* signed out anyway */ }
    signedOut('You have been signed out everywhere');
  });
}

function loginView(message) {
  document.title = 'Sign in · Voter Register';
  renderUser();
  document.getElementById('nav').innerHTML = '';
  main.innerHTML = `<form class="card login" id="login-form">
      <h1>Sign in</h1>
      <p class="muted">Citizens sign in with their citizen ID.</p>
      ${message ? `<div class="error" style="margin-bottom:12px">${esc(message)}</div>` : ''}
      <label for="username">Username<input id="username" name="username" autocomplete="username" required></label>
      <label for="password">Password<input type="password" id="password" name="password" autocomplete="current-password" required></label>
      <div id="login-error"></div>
      <button class="primary">Sign in</button></form>`;
  const form = document.getElementById('login-form');
  form.username.focus();
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const error = document.getElementById('login-error');
    error.innerHTML = '';
    if (!form.reportValidity()) return;
    const button = form.querySelector('button');
    button.disabled = true;
    try {
      const result = await api('auth/login', { method: 'POST', body: JSON.stringify({ username: form.username.value.trim(), password: form.password.value }) });
      token = result.token;
      storage.set(token);
      me = result.user;
      renderUser();
      route();
    } catch (err) {
      error.innerHTML = `<div class="error" style="margin-bottom:12px">${esc(err.message)}</div>`;
      button.disabled = false;
    }
  });
}

// --- Parliament, see GET /api/parliament and js/chamber.js

const fmtDate = d => d ? new Date(String(d).slice(0, 10) + 'T00:00:00').toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' }) : '';
const signed = n => n > 0 ? `+${fmtNum(n)}` : n < 0 ? `−${fmtNum(-n)}` : '0';
const swatch = (colour, hollow) => `<span class="swatch${hollow ? ' hollow' : ''}" style="${hollow ? 'border-color' : 'background'}:${esc(colour)}" aria-hidden="true"></span>`;

const pct = f => `${(f * 100).toFixed(1)}%`;

function statusPill(status) {
  return status ? `<span class="pill status-${esc(status.toLowerCase())}">${esc(status.charAt(0) + status.slice(1).toLowerCase())}</span>` : '';
}

// A constituency's member, in party colour and linking to their voter record, or its vacancy
function memberCell(r) {
  const m = r.member;
  if (m) return `${swatch(m.partyColour || 'var(--muted)')}${m.voterId ? `<a href="${href('voters', m.voterId)}">${esc(m.name)}</a>` : esc(m.name)} <span class="muted">${esc(m.partyCode)}</span>`;
  const v = r.vacancy;
  if (v) return `<span class="muted">Vacant${v.byElectionDate ? `, by-election <a href="${href('elections', v.byElectionId)}">${esc(fmtDate(v.byElectionDate))}</a>` : ''}</span>`;
  return '<span class="muted">–</span>';
}

function winnerCell(r) {
  const w = (r.candidates || []).find(c => c.elected);
  return w ? `${swatch(w.partyColour || 'var(--muted)')}${esc(w.name)} <span class="muted">${esc(w.partyCode)}</span>` : '<span class="muted">–</span>';
}

// A contest's result: votes, share bars and change, or the candidates until it's declared
function contestResults(r) {
  const declared = r.status === 'DECLARED';
  const all = r.candidates || [];
  const standing = all.filter(c => c.partyCode !== 'INVALID');
  const spoilt = all.find(c => c.partyCode === 'INVALID');
  if (!declared) {
    return `<section class="card"><h2>${r.status === 'SCHEDULED' ? 'Standing' : 'Polls ' + (r.status === 'OPEN' ? 'open' : 'closed, counting')}</h2>
      <p class="muted">${standing.length} candidate${standing.length === 1 ? '' : 's'}. The result is shown once it's declared.</p></section>`;
  }
  standing.sort((a, b) => (b.votes || 0) - (a.votes || 0));
  const max = Math.max(...standing.map(c => c.share || 0), 0.01);
  return `<section class="card"><h2>Result</h2>
    <div class="result-summary">
      <div><span class="muted">Electorate</span><strong>${fmtNum(r.electorate || 0)}</strong></div>
      <div><span class="muted">Turnout</span><strong>${r.turnout === null ? '–' : pct(r.turnout)}</strong></div>
      <div><span class="muted">Majority</span><strong>${fmtNum(r.majority || 0)}</strong></div>
      ${spoilt?.votes ? `<div><span class="muted">Spoilt ballots</span><strong>${fmtNum(spoilt.votes)}</strong></div>` : ''}</div>
    <div class="table-wrap"><table class="results"><thead><tr><th scope="col">Candidate</th><th scope="col">Party</th><th scope="col" class="num">Votes</th>
      <th scope="col">Share</th><th scope="col" class="num">Change</th></tr></thead><tbody>
      ${standing.map(c => `<tr class="${c.elected ? 'elected' : ''}"><td>${c.voterId ? `<a href="${href('voters', c.voterId)}">${esc(c.name)}</a>` : esc(c.name)}${c.elected ? ' <span class="pill yes">Elected</span>' : ''}</td>
        <td>${swatch(c.partyColour || 'var(--muted)')}${esc(c.partyName)}</td><td class="num">${fmtNum(c.votes || 0)}</td>
        <td class="share"><span class="bar" style="width:${((c.share || 0) / max * 100).toFixed(1)}%;background:${esc(c.partyColour || 'var(--muted)')}"></span><span>${pct(c.share || 0)}</span></td>
        <td class="num">${c.shareChange === null || c.shareChange === undefined ? '' : `${c.shareChange >= 0 ? '+' : '−'}${Math.abs(c.shareChange * 100).toFixed(1)}`}</td></tr>`).join('')}
    </tbody></table></div>
    ${r.previousContestId ? `<p class="hint">Change is in percentage points, since the <a href="${href('contests', r.previousContestId)}">previous contest</a>.</p>` : ''}</section>`;
}

// The signed in voter's ballot, see GET and POST /api/ballot
async function ballotView() {
  renderNav('ballot');
  main.innerHTML = '<p class="muted">Loading…</p>';
  let b;
  try {
    b = await api('ballot');
  } catch (e) {
    if (e instanceof SignedOut) return;
    main.innerHTML = `<div class="page-head"><h1>Your ballot</h1></div><section class="card"><div class="empty">${esc(e.message)}</div></section>`;
    return;
  }
  const hours = `${esc(String(b.pollsOpen).slice(0, 5))} to ${esc(String(b.pollsClose).slice(0, 5))}`;
  const head = `<div class="page-head"><div><h1>Your ballot</h1><div class="muted"><a href="${href('elections', b.electionId)}">${esc(b.election)}</a> · ${esc(b.constituency)} · ${esc(fmtDate(b.electionDate))}</div></div></div>`;
  const standing = b.candidates.filter(c => c.partyCode !== 'INVALID');
  const spoil = b.candidates.find(c => c.partyCode === 'INVALID');
  if (b.voted) {
    main.innerHTML = `${head}<section class="card"><h2>You have voted</h2><p>Your vote in ${esc(b.election)} has been cast. How you voted is secret: it isn't stored with your name.</p></section>`;
    return;
  }
  if (!b.open) {
    main.innerHTML = `${head}<section class="card"><h2>Polling day is ${esc(fmtDate(b.electionDate))}</h2>
      <p>Polls are open from ${hours}. You can vote here then.</p>
      ${standing.length ? `<h3>Candidates</h3><ul class="plain">${standing.map(c => `<li>${swatch(c.partyColour || 'var(--muted)')}${esc(c.name)} <span class="muted">${esc(c.partyName)}</span></li>`).join('')}</ul>` : '<p class="muted">No candidates have been nominated yet.</p>'}</section>`;
    return;
  }
  main.innerHTML = `${head}<form class="card" id="ballot-form"><fieldset class="ballot"><legend><h2>Vote for one candidate</h2><span class="muted">Polls close at ${esc(String(b.pollsClose).slice(0, 5))}</span></legend>
      ${standing.map(c => `<label class="ballot-option"><input type="radio" name="candidate" value="${c.id}" required>
        ${swatch(c.partyColour || 'var(--muted)')}<span><strong>${esc(c.name)}</strong><br><span class="muted">${esc(c.partyName)}</span></span></label>`).join('')}
      ${spoil ? `<label class="ballot-option spoil"><input type="radio" name="candidate" value="${spoil.id}"><span>Spoil my ballot<br><span class="muted">Counted as a vote, for no candidate</span></span></label>` : ''}
    </fieldset><div id="ballot-step"><div class="actions"><button class="primary">Continue</button></div></div></form>`;
  const form = document.getElementById('ballot-form');
  form.addEventListener('submit', e => {
    e.preventDefault();
    if (!form.reportValidity()) return;
    const id = Number(form.candidate.value);
    const choice = b.candidates.find(c => c.id === id);
    form.querySelectorAll('input').forEach(i => { i.disabled = true; });
    const step = document.getElementById('ballot-step');
    step.innerHTML = `<div class="confirm-box"><p>${choice.partyCode === 'INVALID' ? 'You are spoiling your ballot.' : `You are voting for <strong>${esc(choice.name)}</strong>, ${esc(choice.partyName)}.`} You can't change your vote once it's cast.</p>
      <div class="actions"><button type="button" class="primary" id="cast">Cast my vote</button><button type="button" id="back">Back</button></div><div id="ballot-error"></div></div>`;
    document.getElementById('cast').focus();
    document.getElementById('back').addEventListener('click', () => ballotView());
    document.getElementById('cast').addEventListener('click', async ev => {
      ev.currentTarget.disabled = true;
      try {
        await api('ballot', { method: 'POST', body: JSON.stringify({ contestId: b.contestId, candidateId: id }) });
        toast('Your vote has been cast');
        ballotView();
      } catch (err) {
        if (err instanceof SignedOut) return;
        document.getElementById('ballot-error').innerHTML = `<div class="error" style="margin-top:12px">${esc(err.message)}</div>`;
      }
    });
  });
}

// Whether an election is open or being counted, when the parliament page refreshes itself
async function electionUnderway() {
  const [open, closed] = await Promise.all(['OPEN', 'CLOSED'].map(s => api(`elections?status=${s}&size=1`).catch(() => null)));
  return Boolean(open?.page.totalElements || closed?.page.totalElements);
}

async function parliamentView(params) {
  renderNav('parliament');
  clearTimeout(parliamentView.timer);
  const state = { highlight: params.party || null, q: '', sort: 'constituency', desc: false, data: null };
  main.innerHTML = `<div class="page-head"><div><h1>Parliament</h1><div id="p-summary" class="muted">Loading…</div></div>
      <form class="filters" id="p-controls"><label>As of<input type="date" name="date" value="${esc(params.date || '')}"></label>
        <label>Compare with<select name="compareTo"><option value="">Previous general election</option></select></label>
        ${params.date || params.compareTo ? '<a class="button" href="#/parliament">Today</a>' : ''}</form></div>
    <div class="parliament-grid">
      <section class="card chamber-card"><div class="chamber-wrap"><svg id="p-chamber"></svg></div></section>
      <div class="parliament-side">
        <section class="card" id="p-panel" hidden></section>
        <section class="card"><h2>Parties</h2><div id="p-legend"></div></section>
      </div>
    </div>
    <section class="card"><h2>Seats over time</h2><div id="p-history"><p class="muted">Loading…</p></div></section>
    <section class="card"><div class="related-head"><h2>Members</h2></div>
      <form class="filters" id="p-member-filters" style="margin-bottom:12px"><label>Party<select name="party"><option value="">Any</option></select></label>
        <label>Search<input type="search" name="q" placeholder="Member or constituency"></label></form>
      <div id="p-members"></div></section>`;

  const controls = document.getElementById('p-controls');
  const go = changes => { location.hash = href('parliament', undefined, { date: params.date, compareTo: params.compareTo, ...changes }); };
  controls.date.addEventListener('change', () => go({ date: controls.date.value }));
  controls.compareTo.addEventListener('change', () => go({ compareTo: controls.compareTo.value }));
  api('elections?type=NATIONAL&status=DECLARED&size=50&sort=electionDate,desc').then(page => {
    controls.compareTo.insertAdjacentHTML('beforeend', page.content.map(e =>
      `<option value="${e.id}" ${String(params.compareTo) === String(e.id) ? 'selected' : ''}>${esc(e.name)}</option>`).join(''));
  }).catch(() => {});

  const filters = document.getElementById('p-member-filters');
  filters.party.addEventListener('change', () => { state.highlight = filters.party.value || null; draw(); });
  filters.q.addEventListener('input', () => { state.q = filters.q.value.trim().toLowerCase(); drawMembers(); });
  filters.addEventListener('submit', e => e.preventDefault());

  const draw = () => { drawChamber(); drawLegend(); drawMembers(); };
  let chamber = null;

  function drawChamber() {
    chamber = renderChamber(document.getElementById('p-chamber'), state.data, { highlight: state.highlight, onSelect: showSeat });
  }

  function drawLegend() {
    const p = state.data;
    const rows = p.parties.filter(x => x.seats > 0 || x.change).sort((a, b) => b.seats - a.seats || a.name.localeCompare(b.name));
    const row = (code, label, seats, change, note, sw) => `<tr class="${state.highlight === code ? 'selected' : ''}">
        <td><button type="button" class="legend-row" data-party="${esc(code)}" aria-pressed="${state.highlight === code}">${sw}${esc(label)}</button>${note ? `<div class="hint">${esc(note)}</div>` : ''}</td>
        <td class="num">${fmtNum(seats)}</td><td class="num">${change === null ? '' : signed(change)}</td></tr>`;
    document.getElementById('p-legend').innerHTML = `<div class="table-wrap"><table class="legend"><thead><tr><th scope="col">Party</th><th scope="col" class="num">Seats</th>
        <th scope="col" class="num" title="Since ${esc(p.compareToName || 'the comparison election')}">Change</th></tr></thead><tbody>
      ${rows.map(x => row(x.code, x.name, x.seats, x.change,
        x.code === 'SPK' ? 'In the chair, not counted for a party' : x.abstains ? "Don't take their seats" : x.code === p.government ? (p.hung ? 'Largest party, no majority' : 'Government') : '',
        swatch(x.colour))).join('')}
      ${p.vacant ? row('VACANT', 'Vacant', p.vacant, null, 'Awaiting a by-election', swatch('var(--muted)', true)) : ''}</tbody></table></div>
      ${state.highlight ? '<button type="button" id="p-clear" style="margin-top:8px">Show all parties</button>' : ''}
      <p class="hint">Changes are since ${esc(p.compareToName || 'the comparison election')}.</p>`;
    document.querySelectorAll('#p-legend [data-party]').forEach(b => b.addEventListener('click', () => {
      state.highlight = state.highlight === b.dataset.party ? null : b.dataset.party;
      draw();
    }));
    document.getElementById('p-clear')?.addEventListener('click', () => { state.highlight = null; draw(); });
    const sel = filters.party;
    const options = ['<option value="">Any</option>', ...rows.map(x => `<option value="${esc(x.code)}">${esc(x.name)}</option>`),
      p.vacant ? '<option value="VACANT">Vacant</option>' : ''];
    sel.innerHTML = options.join('');
    sel.value = state.highlight || '';
  }

  function drawMembers() {
    const p = state.data;
    const party = Object.fromEntries(p.parties.map(x => [x.code, x]));
    let rows = [
      ...p.members.map(m => ({ code: m.partyCode, constituency: m.constituency, constituencyId: m.constituencyId, name: m.name, voterId: m.voterId,
        partyName: m.partyName, colour: m.partyColour, elected: m.electedOn, note: m.byElection ? 'by-election' : '' })),
      ...p.vacancies.map(v => ({ code: 'VACANT', constituency: v.constituency, constituencyId: v.constituencyId, name: null,
        partyName: `Vacant, was ${party[v.partyCode]?.name || v.partyCode}`, colour: party[v.partyCode]?.colour, hollow: true,
        elected: null, note: v.byElectionDate ? `by-election ${fmtDate(v.byElectionDate)}` : '' })),
    ];
    if (state.highlight) rows = rows.filter(r => r.code === state.highlight);
    if (state.q) rows = rows.filter(r => r.constituency.toLowerCase().includes(state.q) || (r.name || '').toLowerCase().includes(state.q));
    const key = { constituency: r => r.constituency, name: r => r.name || '', party: r => r.partyName, elected: r => r.elected || '' }[state.sort];
    rows.sort((a, b) => key(a).localeCompare(key(b)) * (state.desc ? -1 : 1) || a.constituency.localeCompare(b.constituency));
    const th = (k, label) => `<th scope="col" aria-sort="${state.sort === k ? (state.desc ? 'descending' : 'ascending') : 'none'}"><button type="button" data-sort="${k}">${label}${state.sort === k ? (state.desc ? ' ↓' : ' ↑') : ''}</button></th>`;
    const box = document.getElementById('p-members');
    box.innerHTML = rows.length ? `<div class="table-wrap"><table><thead><tr>${th('constituency', 'Constituency')}${th('name', 'Member')}${th('party', 'Party')}${th('elected', 'Elected')}</tr></thead>
      <tbody>${rows.map(r => `<tr><td><a href="${href('constituencies', r.constituencyId)}">${esc(r.constituency)}</a></td>
        <td>${r.name ? (r.voterId ? `<a href="${href('voters', r.voterId)}">${esc(r.name)}</a>` : esc(r.name)) : '<span class="muted">–</span>'}</td>
        <td>${swatch(r.colour || 'var(--muted)', r.hollow)}${esc(r.partyName)}</td>
        <td>${r.elected ? esc(fmtDate(r.elected)) : ''}${r.note ? ` <span class="muted">${esc(r.note)}</span>` : ''}</td></tr>`).join('')}</tbody></table></div>
      <div class="pager"><span>${fmtNum(rows.length)} seat${rows.length === 1 ? '' : 's'}</span></div>` : '<div class="empty">No seats match.</div>';
    box.querySelectorAll('[data-sort]').forEach(b => b.addEventListener('click', () => {
      state.desc = state.sort === b.dataset.sort ? !state.desc : false;
      state.sort = b.dataset.sort;
      drawMembers();
    }));
  }

  async function showSeat(seat) {
    const panel = document.getElementById('p-panel');
    const m = seat.member;
    const v = seat.vacancy;
    const constituencyId = (m || v).constituencyId;
    panel.hidden = false;
    panel.innerHTML = `<div class="related-head"><h2>${esc((m || v).constituency)}</h2><button type="button" id="p-panel-close" aria-label="Close">×</button></div>
      ${m ? `<p>${swatch(seat.party.colour)}<strong>${m.voterId ? `<a href="${href('voters', m.voterId)}">${esc(m.name)}</a>` : esc(m.name)}</strong><br>
          <span class="muted">${esc(seat.party.name)} · elected ${esc(fmtDate(m.electedOn))}${m.byElection ? ' at a by-election' : ''}</span></p>`
        : `<p>${swatch(seat.party.colour, true)}<strong>Vacant</strong><br><span class="muted">Last held by ${esc(seat.party.name)} · ${esc(v.reason?.toLowerCase() || 'vacated')} ${esc(fmtDate(v.vacatedOn))}
          ${v.byElectionDate ? `<br>By-election ${v.byElectionId ? `<a href="${href('elections', v.byElectionId)}">${esc(fmtDate(v.byElectionDate))}</a>` : esc(fmtDate(v.byElectionDate))}` : ''}</span></p>`}
      <p><a href="${href('constituencies', constituencyId)}">Constituency details</a></p>
      <h3>Contests</h3><div id="p-panel-contests"><p class="muted">Loading…</p></div>`;
    document.getElementById('p-panel-close').addEventListener('click', () => { panel.hidden = true; chamber?.focus(constituencyId); });
    try {
      const page = await api(`contests?constituencyId=${constituencyId}&size=5&sort=election.electionDate,desc`);
      document.getElementById('p-panel-contests').innerHTML = page.content.length ? `<ul class="plain">${page.content.map(c => {
        const winner = (c.candidates || []).find(x => x.elected);
        return `<li><a href="${href('contests', c.id)}">${esc(c.election)}</a> <span class="muted">${esc(fmtDate(c.electionDate))}</span><br>
          ${winner ? `${swatch(winner.partyColour)}${esc(winner.name)} <span class="muted">${esc(winner.partyCode)}${c.majority ? `, majority ${fmtNum(c.majority)}` : ''}</span>` : `<span class="muted">${esc(c.status.toLowerCase())}</span>`}</li>`;
      }).join('')}</ul>` : '<p class="muted">No contests.</p>';
    } catch (e) {
      if (!(e instanceof SignedOut)) document.getElementById('p-panel-contests').innerHTML = `<div class="error">${esc(e.message)}</div>`;
    }
  }

  async function load() {
    const p = await api(`parliament${qs({ date: params.date, compareTo: params.compareTo })}`);
    if (!location.hash.startsWith('#/parliament')) return;
    state.data = p;
    const gov = p.parties.find(x => x.code === p.government);
    document.getElementById('p-summary').innerHTML = [
      `As of ${esc(fmtDate(p.asOf))}`,
      gov ? `${esc(gov.name)} ${p.hung ? 'is the largest party, a hung parliament' : 'government'}` : '',
      gov ? `working majority ${fmtNum(p.workingMajority)}` : '',
      p.vacant ? `${fmtNum(p.vacant)} vacant seat${p.vacant === 1 ? '' : 's'}` : '',
    ].filter(Boolean).join(' · ');
    if (!controls.date.value) controls.date.value = p.asOf;
    draw();
  }

  try {
    await load();
  } catch (e) {
    if (e instanceof SignedOut) return;
    main.innerHTML = `<div class="error">${esc(e.message)}</div>`;
    return;
  }
  renderHistory(document.getElementById('p-history'), state.data, date => go({ date }));

  // Refreshes while an election is open or being counted, unless looking at a past date
  const refresh = async () => {
    if (!location.hash.startsWith('#/parliament') || params.date) return;
    if (await electionUnderway()) {
      try { await load(); } catch { /* try again next time */ }
    }
    parliamentView.timer = setTimeout(refresh, 30000);
  };
  if (!params.date) parliamentView.timer = setTimeout(refresh, 30000);
}

// A stacked step chart of seats by party, from GET /api/parliament/history, with the events marked. Clicking an
// event calls pick with its date.
async function renderHistory(box, parliament, pick) {
  let points;
  try {
    points = (await api('parliament/history')).filter(h => Object.keys(h.seats).length);
  } catch (e) {
    if (!(e instanceof SignedOut)) box.innerHTML = `<div class="error">${esc(e.message)}</div>`;
    return;
  }
  if (!points.length) { box.innerHTML = '<div class="empty">No history yet.</div>'; return; }
  const party = Object.fromEntries(parliament.parties.map(x => [x.code, x]));
  // The parties with ten or more seats at some point, the rest are Other
  const peak = {};
  for (const h of points) for (const [c, n] of Object.entries(h.seats)) peak[c] = Math.max(peak[c] || 0, n);
  const named = Object.keys(peak).filter(c => peak[c] >= 10)
    .sort((a, b) => (a === parliament.government ? -1 : b === parliament.government ? 1 : peak[b] - peak[a]));
  const series = [
    ...named.map(c => ({ code: c, name: party[c]?.name || c, colour: party[c]?.colour || '#8a8f98', value: h => h.seats[c] || 0 })),
    { code: 'OTHER', name: 'Other parties', colour: '#9aa1ab', value: h => Object.entries(h.seats).filter(([c]) => !named.includes(c)).reduce((s, [, n]) => s + n, 0) },
    { code: 'VACANT', name: 'Vacant', colour: 'transparent', hollow: true, value: h => h.vacant || 0 },
  ];
  const W = 1000, H = 210, L = 40, R = 12, T = 10, B = 28;
  const t0 = new Date(points[0].date).getTime();
  const end = new Date(parliament.asOf > points[points.length - 1].date ? parliament.asOf : points[points.length - 1].date).getTime() + 86400000 * 30;
  const x = d => L + (new Date(d).getTime() - t0) / (end - t0) * (W - L - R);
  const total = 650;
  const y = v => T + (1 - v / total) * (H - T - B);
  const xs = points.map(h => x(h.date)).concat(x(new Date(end).toISOString().slice(0, 10)));
  let base = points.map(() => 0);
  const paths = series.map(s => {
    const lo = base;
    const hi = points.map((h, i) => lo[i] + s.value(h));
    base = hi;
    let d = '';
    points.forEach((h, i) => { d += `${i ? 'L' : 'M'}${xs[i]},${y(hi[i])}H${xs[i + 1]}`; });
    for (let i = points.length - 1; i >= 0; i--) d += `L${xs[i + 1]},${y(lo[i])}H${xs[i]}`;
    return `<path d="${d}Z" fill="${esc(s.colour)}" class="${s.hollow ? 'hist-vacant' : 'hist-area'}"><title>${esc(s.name)}</title></path>`;
  });
  const years = [];
  for (let yr = new Date(t0).getFullYear() + 1; new Date(`${yr}-01-01`).getTime() < end; yr++) years.push(yr);
  const grid = [0, 326, 650].map(v => `<line x1="${L}" x2="${W - R}" y1="${y(v)}" y2="${y(v)}" class="hist-grid${v === 326 ? ' majority' : ''}"></line>
    <text x="${L - 6}" y="${y(v) + 4}" text-anchor="end" class="hist-axis">${v}</text>`).join('');
  const ticks = years.map(yr => `<text x="${x(`${yr}-01-01`)}" y="${H - 8}" text-anchor="middle" class="hist-axis">${yr}</text>`).join('');
  const events = points.map((h, i) => `<g class="hist-event" data-i="${i}" tabindex="0" role="button" aria-label="${esc(fmtDate(h.date))}: ${esc(h.event || 'seats')}. Show the parliament on this date">
      <line x1="${xs[i]}" x2="${xs[i]}" y1="${T}" y2="${H - B}"></line><rect x="${xs[i] - 6}" y="${T}" width="12" height="${H - B - T}" fill="transparent"></rect>
      <circle cx="${xs[i]}" cy="${H - B}" r="4.5"></circle></g>`).join('');
  box.innerHTML = `<div class="hist-legend">${series.filter(s => points.some(h => s.value(h))).map(s =>
      `<span>${swatch(s.hollow ? 'var(--muted)' : s.colour, s.hollow)}${esc(s.name)}</span>`).join('')}</div>
    <div class="hist-wrap"><svg viewBox="0 0 ${W} ${H}" class="hist" role="img" aria-label="Seats by party over time, ${points.length} changes since ${esc(fmtDate(points[0].date))}">
      ${paths.join('')}${grid}${ticks}${events}</svg><div class="chamber-tip" role="tooltip" hidden></div></div>
    <p class="hint">Each line is a declaration or a vacancy. Choose one to see the parliament on that date.</p>`;
  const tip = box.querySelector('.chamber-tip');
  const wrap = box.querySelector('.hist-wrap');
  box.querySelectorAll('.hist-event').forEach(g => {
    const h = points[Number(g.dataset.i)];
    const show = () => {
      const rows = series.map(s => [s, s.value(h)]).filter(([, v]) => v).map(([s, v]) => `${swatch(s.hollow ? 'var(--muted)' : s.colour, s.hollow)}${esc(s.name)} ${fmtNum(v)}`);
      tip.innerHTML = `<strong>${esc(fmtDate(h.date))}</strong>${h.event ? `<br>${esc(h.event)}` : ''}<br>${rows.join('<br>')}`;
      tip.hidden = false;
      const gb = g.getBoundingClientRect();
      const wb = wrap.getBoundingClientRect();
      const left = gb.left - wb.left + gb.width / 2 + 10;
      tip.style.left = `${left + tip.offsetWidth > wrap.clientWidth ? left - tip.offsetWidth - 20 : left}px`;
      tip.style.top = '4px';
    };
    g.addEventListener('mouseenter', show);
    g.addEventListener('focus', show);
    g.addEventListener('mouseleave', () => { tip.hidden = true; });
    g.addEventListener('blur', () => { tip.hidden = true; });
    g.addEventListener('click', () => pick(h.date));
    g.addEventListener('keydown', e => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); pick(h.date); } });
  });
}

// --- Router

function route() {
  if (!me) return loginView();
  const [path, query = ''] = location.hash.replace(/^#\/?/, '').split('?');
  const params = Object.fromEntries(new URLSearchParams(query));
  const [resource, id] = path.split('/').map(decodeURIComponent);
  document.getElementById('nav').classList.remove('open');
  window.scrollTo(0, 0);
  if (!resource) {
    document.title = 'Voter Register';
    return dashboard();
  }
  if (resource === 'account') {
    document.title = 'Account · Voter Register';
    return account();
  }
  if (resource === 'ballot') {
    document.title = 'Your ballot · Voter Register';
    return ballotView();
  }
  if (resource === 'parliament') {
    document.title = 'Parliament · Voter Register';
    return parliamentView(params);
  }
  if (!RESOURCES[resource]) {
    main.innerHTML = '<div class="error">Page not found</div>';
    return;
  }
  document.title = `${RESOURCES[resource].title} · Voter Register`;
  if (id === 'new') return editForm(resource, null, params);
  if (id) return detail(resource, id);
  return list(resource, params);
}

// Signs in with the saved token, if there is one
async function start() {
  if (token) {
    try {
      me = await api('auth/me');
    } catch (e) {
      if (e instanceof SignedOut) return;
      main.innerHTML = `<div class="error">${esc(e.message)}</div>`;
      return;
    }
  }
  renderUser();
  route();
}

window.addEventListener('hashchange', route);
start();
