export default {
  i18nSectionTitle: 'Localized Labels (Optional)',
  i18nSectionHint: 'Falls back to default label when blank; takes effect immediately after switching language',
  i18nPlaceholder: 'Enter {lang} display label',
  menu: {
    title: 'Menu Management',
    subtitle: 'Manage system directories, dynamic routes, button permissions and multilingual labels',
    createTop: 'New Menu',
    createChild: 'Add Child',
    permName: 'Menu / Button Name',
    permCode: 'Permission Code',
    permType: 'Node Type',
    routePath: 'Route Path',
    component: 'View Component',
    visible: 'Visible',
    sortOrder: 'Order'
  },
  dict: {
    title: 'Data Dictionaries',
    subtitle: 'Manage platform business enums and multilingual display labels',
    refreshCache: 'Refresh Cache',
    createType: 'New Dictionary',
    createItem: 'New Item',
    itemLabel: 'Item Label',
    itemValue: 'Item Value'
  },
  user: {
    title: 'User Management',
    subtitle: 'Manage accounts, multi-organization positions and role assignments',
    create: 'New User'
  },
  role: {
    title: 'Roles & Permissions',
    subtitle: 'Configure data scopes, menu/button permissions and skill allowlists',
    create: 'New Role'
  },
  org: {
    title: 'Organizations',
    subtitle: 'Manage hierarchical organization tree and department leaders',
    create: 'New Organization'
  },
  file: {
    title: 'File Center',
    subtitle: 'Manage uploaded documents and media with online preview and short-lived sharing',
    upload: 'Upload File'
  },
  integration: {
    title: 'External Integrations',
    subtitle: 'Register external REST / SOAP endpoints as Agent tools or workflow nodes',
    logsTitle: 'Integration Logs'
  }
} as const
