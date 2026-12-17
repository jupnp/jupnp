import React from 'react';
import {Redirect} from '@docusaurus/router';
import {useVersions} from '@docusaurus/plugin-content-docs/client';

// Address for links from outside the website, such as release notes, because the path of the 4.x documentation changes
// when a newer version becomes the default. The build fails when the migration page can't be found.
function Migration() {
  const version = useVersions(undefined).find(({label}) => label === '4.x')!;
  const doc = version.docs.find(({id}) => id === 'migration')!;

  return <Redirect to={doc.path} />;
}

export default Migration;
