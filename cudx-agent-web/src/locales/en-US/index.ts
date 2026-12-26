import type { AppMessageSchema } from '../schema'
import common from './common'
import layout from './layout'
import auth from './auth'
import system from './system'
import trace from './trace'
import pages from './pages'
import components from './components'
import agent from './agent'
import knowledge from './knowledge'
import workflow from './workflow'
import ops from './ops'

const messages = {
  common,
  layout,
  auth,
  system,
  trace,
  pages,
  components,
  agent,
  knowledge,
  workflow,
  ops
} as const satisfies AppMessageSchema

export default messages
