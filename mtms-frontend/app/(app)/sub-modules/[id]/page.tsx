import { SubModuleScreen } from '@/components/screens/SubModuleScreen';

/**
 * A module's detail page.
 *
 * The route stays dynamic, which is what a module reached straight from a URL needs: the
 * id is read from the path by the client screen, and the data it renders came from the
 * snapshot the layout already fetched.
 */
export default function SubModulePage() {
  return <SubModuleScreen />;
}
